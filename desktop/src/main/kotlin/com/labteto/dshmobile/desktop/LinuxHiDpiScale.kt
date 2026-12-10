package com.labteto.dshmobile.desktop

import com.labteto.dshmobile.runtime.ProcessUtils
import java.io.File
import java.util.Locale

/**
 * Linux/Wayland HiDPI scaling via official desktop/compositor parameters before AWT initializes.
 *
 * OpenJDK's Linux X11 backend (`sun.awt.X11GraphicsDevice.initScaleFactor`) truncates any
 * `sun.java2d.uiScale >= 1.0` via `(int) debugScale` (`d2i`), so passing a fractional value like
 * `1.5` silently drops the entire UI back to `1x` AND bypasses `getNativeScale()`.
 *
 * Resolution order (must run before any AWT call initializes the graphics environment):
 *   1. Explicit override: `sun.java2d.uiScale` / `DSH_UI_SCALE` / `-Ddsh.uiScale` (via `--scale`);
 *   2. Standard toolkit env vars: `GDK_SCALE`, `QT_SCALE_FACTOR`, `J2D_UISCALE`;
 *   3. Official GNOME/Wayland compositor scale:
 *        - Mutter D-Bus `org.gnome.Mutter.DisplayConfig.GetCurrentState` (primary logical monitor)
 *        - `~/.config/monitors.xml` (GNOME's persisted display config)
 *        - `gsettings get org.gnome.desktop.interface scaling-factor` (when non-zero)
 *      multiplied by `text-scaling-factor` only when `> 1.05`;
 *   4. Official KDE Plasma scale (`kreadconfig6`/`kreadconfig5` `kscreenrc`, `~/.local/share/kscreen`);
 *   5. Official X11/XWayland DPI (`xrdb -query` -> `Xft.dpi / 96`);
 *   6. Last-resort physical PPI from Linux kernel sysfs EDID (`/sys/class/drm/<connector>/edid` + `modes`).
 *
 * On Linux, the resolved scale is rounded via `Math.round` (matching OpenJDK's own
 * `X11GraphicsDevice.getNativeScale()`) before setting `sun.java2d.uiScale` so fractional scales
 * like 1.5/1.75 are never silently truncated to 1x by OpenJDK's `d2i`.
 */
internal object LinuxHiDpiScale {

    private val MUTTER_MONITOR_REGEX = Regex(
        """\(\s*(?:int32\s+)?-?\d+\s*,\s*(?:int32\s+)?-?\d+\s*,\s*(?:double\s+)?(\d+(?:\.\d+)?)\s*,\s*(?:uint32\s+)?\d+\s*,\s*(true|false)\s*,""",
    )
    private val MONITORS_XML_BLOCK_REGEX = Regex("""<logicalmonitor>(.*?)</logicalmonitor>""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val MONITORS_XML_SCALE_REGEX = Regex("""<scale>\s*(\d+(?:\.\d+)?)\s*</scale>""")
    private val MONITORS_XML_PRIMARY_REGEX = Regex("""<primary>\s*yes\s*</primary>""")
    private val DIGITS_REGEX = Regex("""(\d+)""")
    private val KDE_SCALE_REGEX = Regex(""""scale"\s*:\s*(\d+(?:\.\d+)?)""")
    private val XRDB_DPI_REGEX = Regex("""(?m)^\s*Xft\.dpi\s*:\s*(\d+(?:\.\d+)?)""")

    fun applyComputedUiScale() {
        val isLinux = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("linux")

        val existingProp = System.getProperty("sun.java2d.uiScale")?.trim()
        if (!existingProp.isNullOrEmpty()) {
            val parsed = existingProp.removeSuffix("x").toDoubleOrNull()
            if (isLinux && parsed != null && parsed >= 1.0) {
                val rounded = kotlin.math.round(parsed).toInt().coerceAtLeast(1)
                if (kotlin.math.abs(parsed - rounded) > 0.01) {
                    DesktopRuntime.logEvent("uiScale: prop=$existingProp rounded=$rounded (OpenJDK Linux X11 integer uiScale)")
                    System.setProperty("sun.java2d.uiScale", rounded.toString())
                }
            }
            return
        }

        val forced = (System.getenv("DSH_UI_SCALE") ?: System.getProperty("dsh.uiScale"))
            ?.trim()?.removeSuffix("x")?.toDoubleOrNull()
        if (forced != null && forced > 0.0) {
            val applied = if (isLinux) kotlin.math.round(forced).toInt().coerceAtLeast(1).toString() else forced.toString()
            DesktopRuntime.logEvent("uiScale: source=forced raw=$forced applied=$applied")
            System.setProperty("sun.java2d.uiScale", applied)
            return
        }

        if (!isLinux) return

        val (source, rawScale) = detectLinuxDesktopScale()
        val rounded = if (rawScale != null && rawScale > 0.0) kotlin.math.round(rawScale).toInt().coerceAtLeast(1) else 0
        DesktopRuntime.logEvent("uiScale: source=$source raw=$rawScale applied=${if (rounded >= 2) rounded else "native"}")
        if (rounded >= 2) {
            System.setProperty("sun.java2d.uiScale", rounded.toString())
        }
    }

    private fun detectLinuxDesktopScale(): Pair<String, Double?> {
        for (envName in listOf("GDK_SCALE", "QT_SCALE_FACTOR", "J2D_UISCALE")) {
            val v = System.getenv(envName)?.trim()?.removeSuffix("x")?.toDoubleOrNull()
            if (v != null && v > 0.0) return "env:$envName" to v
        }

        readMutterDisplayConfigScale()?.let { scale ->
            val textMul = readGnomeTextScalingFactor()
            return "gnome-mutter-dbus" to (scale * textMul)
        }

        readGnomeMonitorsXmlScale()?.let { scale ->
            val textMul = readGnomeTextScalingFactor()
            return "gnome-monitors-xml" to (scale * textMul)
        }

        readGnomeScalingFactor()?.let { scale ->
            val textMul = readGnomeTextScalingFactor()
            return "gnome-gsettings" to (scale * textMul)
        }

        readKdeScale()?.let { return "kde-kscreen" to it }

        readXrdbXftScale()?.let { scale ->
            if (scale > 1.05) return "xrdb-xft-dpi" to scale
        }

        readDrmEdidScale()?.let { return "drm-edid-ppi" to it }

        return "none" to null
    }

    private fun runQuickCommand(vararg cmd: String, timeoutMs: Long = 800L): String? =
        ProcessUtils.runSilently(cmd = cmd.toList(), timeoutMs = timeoutMs, mergeStderr = false)

    fun parseMutterDisplayConfigScale(output: String): Double? {
        var primaryScale: Double? = null
        var maxScale: Double? = null
        for (m in MUTTER_MONITOR_REGEX.findAll(output)) {
            val scale = m.groupValues[1].toDoubleOrNull() ?: continue
            if (scale <= 0.0 || scale > 8.0) continue
            val isPrimary = m.groupValues[2] == "true"
            if (isPrimary) primaryScale = scale
            if (maxScale == null || scale > maxScale) maxScale = scale
        }
        return primaryScale ?: maxScale
    }

    private fun readMutterDisplayConfigScale(): Double? {
        val out = runQuickCommand(
            "gdbus", "call", "--session",
            "--dest", "org.gnome.Mutter.DisplayConfig",
            "--object-path", "/org/gnome/Mutter/DisplayConfig",
            "--method", "org.gnome.Mutter.DisplayConfig.GetCurrentState",
        ) ?: return null
        return parseMutterDisplayConfigScale(out)
    }

    fun parseGnomeMonitorsXmlScale(xml: String): Double? {
        var primaryScale: Double? = null
        var maxScale: Double? = null
        for (block in MONITORS_XML_BLOCK_REGEX.findAll(xml)) {
            val body = block.groupValues[1]
            val scale = MONITORS_XML_SCALE_REGEX.find(body)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            if (scale <= 0.0 || scale > 8.0) continue
            if (MONITORS_XML_PRIMARY_REGEX.containsMatchIn(body)) primaryScale = scale
            if (maxScale == null || scale > maxScale) maxScale = scale
        }
        return primaryScale ?: maxScale
    }

    private fun readGnomeMonitorsXmlScale(): Double? {
        val configHome = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
            ?: "${System.getProperty("user.home", "")}/.config"
        val file = File(configHome, "monitors.xml")
        if (!file.isFile) return null
        val xml = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return parseGnomeMonitorsXmlScale(xml)
    }

    private fun readGnomeScalingFactor(): Double? {
        val out = runQuickCommand("gsettings", "get", "org.gnome.desktop.interface", "scaling-factor") ?: return null
        val v = DIGITS_REGEX.find(out)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return if (v >= 1) v.toDouble() else null
    }

    private fun readGnomeTextScalingFactor(): Double {
        val out = runQuickCommand("gsettings", "get", "org.gnome.desktop.interface", "text-scaling-factor") ?: return 1.0
        val v = out.trim().toDoubleOrNull() ?: return 1.0
        return if (v > 1.05 && v <= 4.0) v else 1.0
    }

    private fun readKdeScale(): Double? {
        for (tool in listOf("kreadconfig6", "kreadconfig5")) {
            val out = runQuickCommand(tool, "--file", "kscreenrc", "--group", "KScreen", "--key", "ScaleFactor")
            val v = out?.toDoubleOrNull()
            if (v != null && v > 0.0) return v
        }
        val kscreenDir = File(System.getProperty("user.home", ""), ".local/share/kscreen")
        if (!kscreenDir.isDirectory) return null
        var maxScale: Double? = null
        runCatching {
            kscreenDir.walkTopDown().maxDepth(3).filter { it.isFile && it.extension == "json" }.forEach { f ->
                val text = runCatching { f.readText(Charsets.UTF_8) }.getOrNull() ?: return@forEach
                for (m in KDE_SCALE_REGEX.findAll(text)) {
                    val s = m.groupValues[1].toDoubleOrNull() ?: continue
                    if (s > 0.0 && (maxScale == null || s > maxScale!!)) maxScale = s
                }
            }
        }
        return maxScale
    }

    fun parseXrdbXftScale(output: String): Double? {
        val dpi = XRDB_DPI_REGEX.find(output)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        return if (dpi > 0.0) dpi / 96.0 else null
    }

    private fun readXrdbXftScale(): Double? {
        val out = runQuickCommand("xrdb", "-query") ?: return null
        return parseXrdbXftScale(out)
    }

    fun parseEdidWidthMm(edid: ByteArray): Int? {
        if (edid.size < 128) return null
        if (edid[0] != 0x00.toByte() || edid[7] != 0x00.toByte()) return null
        for (i in 1..6) {
            if (edid[i] != 0xFF.toByte()) return null
        }
        val pixelClock = (edid[54].toInt() and 0xFF) or ((edid[55].toInt() and 0xFF) shl 8)
        if (pixelClock != 0) {
            val hMm = (edid[66].toInt() and 0xFF) or (((edid[68].toInt() and 0xF0) shl 4))
            if (hMm in 80..2500) return hMm
        }
        val hCm = edid[21].toInt() and 0xFF
        return if (hCm in 8..250) hCm * 10 else null
    }

    private fun readDrmEdidScale(): Double? {
        var bestPpi = 0.0
        var maxWidth = 0
        runCatching {
            File("/sys/class/drm").listFiles()?.sortedBy { it.name }?.forEach { dir ->
                val statusFile = File(dir, "status")
                if (!statusFile.isFile) return@forEach
                val status = runCatching { statusFile.readText().trim() }.getOrNull()
                if (status != "connected") return@forEach
                val modes = File(dir, "modes")
                if (!modes.isFile) return@forEach
                val first = modes.bufferedReader().use { it.readLine() } ?: return@forEach
                val parts = first.trim().split("x")
                if (parts.size != 2) return@forEach
                val w = parts[0].toIntOrNull() ?: return@forEach
                if (w > maxWidth) maxWidth = w
                val edidFile = File(dir, "edid")
                if (edidFile.isFile) {
                    val widthMm = runCatching { parseEdidWidthMm(edidFile.readBytes()) }.getOrNull()
                    if (widthMm != null && widthMm > 0) {
                        val ppi = w.toDouble() / (widthMm.toDouble() / 25.4)
                        if (ppi > bestPpi) bestPpi = ppi
                    }
                }
            }
        }
        return when {
            bestPpi >= 180.0 -> 2.0
            bestPpi >= 140.0 -> 1.5
            bestPpi > 0.0 -> 1.0
            maxWidth >= 3200 -> 2.0
            else -> null
        }
    }
}
