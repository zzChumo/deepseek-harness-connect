package com.labteto.dshmobile.desktop

import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.compose.ui.res.painterResource
import com.labteto.dshmobile.connection.AppSettings
import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.desktop.res.DshRes
import com.labteto.dshmobile.desktop.res.LocalDshLocale
import com.labteto.dshmobile.ui.AppRoot
import com.labteto.dshmobile.ui.input.LocalShortcutRouter
import com.labteto.dshmobile.ui.input.ShortcutRouter
import com.labteto.dshmobile.ui.input.matchAppShortcut
import java.util.Locale

/**
 * The Windows/Linux desktop entry point: what `MainActivity` is on a phone.
 *
 * It owns the window, provides the Android-only composition locals the reused screens read
 * (`LocalContext`, `LocalConfiguration`, lifecycle/ViewModelStore), and hands the rest of the app
 * root to `AppRoot` so theme, routing, connect, pair, chat, workspace, and settings stay unified.
 */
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
private fun applyComputedUiScale() {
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
    // 1. Standard toolkit environment variables (GTK/GNOME, Qt/KDE, OpenJDK)
    for (envName in listOf("GDK_SCALE", "QT_SCALE_FACTOR", "J2D_UISCALE")) {
        val v = System.getenv(envName)?.trim()?.removeSuffix("x")?.toDoubleOrNull()
        if (v != null && v > 0.0) return "env:$envName" to v
    }

    // 2. Official GNOME Mutter D-Bus DisplayConfig (works on GNOME Wayland & X11, including Debian Trixie)
    readMutterDisplayConfigScale()?.let { scale ->
        val textMul = readGnomeTextScalingFactor()
        return "gnome-mutter-dbus" to (scale * textMul)
    }

    // 3. Official GNOME persisted display configuration (~/.config/monitors.xml)
    readGnomeMonitorsXmlScale()?.let { scale ->
        val textMul = readGnomeTextScalingFactor()
        return "gnome-monitors-xml" to (scale * textMul)
    }

    // 4. Official GNOME GSettings integer scaling-factor (0 means auto/managed by Mutter)
    readGnomeScalingFactor()?.let { scale ->
        val textMul = readGnomeTextScalingFactor()
        return "gnome-gsettings" to (scale * textMul)
    }

    // 5. Official KDE Plasma scale (kreadconfig6/5 + kscreen json)
    readKdeScale()?.let { return "kde-kscreen" to it }

    // 6. Official X11/XWayland Xrdb Xft.dpi (published by gsd-xsettings, KDE, XFCE, wlroots)
    readXrdbXftScale()?.let { scale ->
        if (scale > 1.05) return "xrdb-xft-dpi" to scale
    }

    // 7. Last resort: true physical PPI from Linux kernel sysfs EDID + connected panel mode
    readDrmEdidScale()?.let { return "drm-edid-ppi" to it }

    return "none" to null
}

private fun runQuickCommand(vararg cmd: String, timeoutMs: Long = 800L): String? = runCatching {
    val proc = ProcessBuilder(*cmd).redirectErrorStream(false).start()
    val finished = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
    if (!finished) {
        proc.destroyForcibly()
        return null
    }
    if (proc.exitValue() != 0) return null
    proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
}.getOrNull()

internal fun parseMutterDisplayConfigScale(output: String): Double? {
    // Logical monitor tuple in org.gnome.Mutter.DisplayConfig.GetCurrentState GVariant output:
    // (int32 x, int32 y, double scale, uint32 transform, bool primary, a(ssss) monitors, a{sv} props)
    val regex = Regex("""\(\s*(?:int32\s+)?-?\d+\s*,\s*(?:int32\s+)?-?\d+\s*,\s*(?:double\s+)?(\d+(?:\.\d+)?)\s*,\s*(?:uint32\s+)?\d+\s*,\s*(true|false)\s*,""")
    var primaryScale: Double? = null
    var maxScale: Double? = null
    for (m in regex.findAll(output)) {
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

internal fun parseGnomeMonitorsXmlScale(xml: String): Double? {
    val blockRegex = Regex("""<logicalmonitor>(.*?)</logicalmonitor>""", setOf(RegexOption.DOT_MATCHES_ALL))
    val scaleRegex = Regex("""<scale>\s*(\d+(?:\.\d+)?)\s*</scale>""")
    val primaryRegex = Regex("""<primary>\s*yes\s*</primary>""")
    var primaryScale: Double? = null
    var maxScale: Double? = null
    for (block in blockRegex.findAll(xml)) {
        val body = block.groupValues[1]
        val scale = scaleRegex.find(body)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
        if (scale <= 0.0 || scale > 8.0) continue
        if (primaryRegex.containsMatchIn(body)) primaryScale = scale
        if (maxScale == null || scale > maxScale) maxScale = scale
    }
    return primaryScale ?: maxScale
}

private fun readGnomeMonitorsXmlScale(): Double? {
    val configHome = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
        ?: "${System.getProperty("user.home", "")}/.config"
    val file = java.io.File(configHome, "monitors.xml")
    if (!file.isFile) return null
    val xml = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
    return parseGnomeMonitorsXmlScale(xml)
}

private fun readGnomeScalingFactor(): Double? {
    val out = runQuickCommand("gsettings", "get", "org.gnome.desktop.interface", "scaling-factor") ?: return null
    val v = Regex("""(\d+)""").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: return null
    // 0 means auto (managed by Mutter), >= 1 is an explicit integer display scale.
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
    val kscreenDir = java.io.File(System.getProperty("user.home", ""), ".local/share/kscreen")
    if (!kscreenDir.isDirectory) return null
    val scaleRegex = Regex(""""scale"\s*:\s*(\d+(?:\.\d+)?)""")
    var maxScale: Double? = null
    runCatching {
        kscreenDir.walkTopDown().maxDepth(3).filter { it.isFile && it.extension == "json" }.forEach { f ->
            val text = runCatching { f.readText(Charsets.UTF_8) }.getOrNull() ?: return@forEach
            for (m in scaleRegex.findAll(text)) {
                val s = m.groupValues[1].toDoubleOrNull() ?: continue
                if (s > 0.0 && (maxScale == null || s > maxScale!!)) maxScale = s
            }
        }
    }
    return maxScale
}

private fun readXrdbXftScale(): Double? {
    val out = runQuickCommand("xrdb", "-query") ?: return null
    val dpi = Regex("""(?m)^\s*Xft\.dpi\s*:\s*(\d+(?:\.\d+)?)""")
        .find(out)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
    return if (dpi > 0.0) dpi / 96.0 else null
}

internal fun parseEdidWidthMm(edid: ByteArray): Int? {
    if (edid.size < 128) return null
    // Check EDID header: 00 FF FF FF FF FF FF 00
    if (edid[0] != 0x00.toByte() || edid[7] != 0x00.toByte()) return null
    for (i in 1..6) {
        if (edid[i] != 0xFF.toByte()) return null
    }
    // Prefer first Detailed Timing Descriptor (bytes 54..71) for exact mm width:
    // byte 66 = lower 8 bits of H image size (mm), upper 4 bits of byte 68 = upper 4 bits.
    val pixelClock = (edid[54].toInt() and 0xFF) or ((edid[55].toInt() and 0xFF) shl 8)
    if (pixelClock != 0) {
        val hMm = (edid[66].toInt() and 0xFF) or (((edid[68].toInt() and 0xF0) shl 4))
        if (hMm in 80..2500) return hMm
    }
    // Fallback to basic display parameters: byte 21 = max horizontal image size in cm.
    val hCm = edid[21].toInt() and 0xFF
    return if (hCm in 8..250) hCm * 10 else null
}

private fun readDrmEdidScale(): Double? {
    var bestPpi = 0.0
    var maxWidth = 0
    runCatching {
        java.io.File("/sys/class/drm").listFiles()?.sortedBy { it.name }?.forEach { dir ->
            val statusFile = java.io.File(dir, "status")
            if (!statusFile.isFile) return@forEach
            val status = runCatching { statusFile.readText().trim() }.getOrNull()
            if (status != "connected") return@forEach
            val modes = java.io.File(dir, "modes")
            if (!modes.isFile) return@forEach
            val first = modes.bufferedReader().use { it.readLine() } ?: return@forEach
            val parts = first.trim().split("x")
            if (parts.size != 2) return@forEach
            val w = parts[0].toIntOrNull() ?: return@forEach
            if (w > maxWidth) maxWidth = w
            val edidFile = java.io.File(dir, "edid")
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

/**
 * The design window is 1280x902 dp, but on a HiDPI panel that can be wider than the screen once
 * the scale factor is applied. Clamp it to the usable area (in logical units) so the window always
 * fits, whatever the session scale reports.
 */
private fun initialWindowSize(): DpSize {
    val environment = runCatching {
        java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
    }.getOrNull() ?: return DpSize(1280.dp, 902.dp)
    val scale = runCatching {
        environment.defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX
    }.getOrDefault(1.0).takeIf { it > 0.0 } ?: 1.0
    // `maximumWindowBounds` is 0x0 on some Wayland/XWayland sessions; fall back to the display mode.
    var availableWidth = runCatching { environment.maximumWindowBounds.width }.getOrDefault(0)
    var availableHeight = runCatching { environment.maximumWindowBounds.height }.getOrDefault(0)
    if (availableWidth < 400 || availableHeight < 300) {
        val mode = runCatching { environment.defaultScreenDevice.displayMode }.getOrNull()
        availableWidth = ((mode?.width ?: 1280) / scale).toInt()
        availableHeight = ((mode?.height ?: 902) / scale).toInt()
    }
    // Keep initial Linux window area below GNOME Mutter's ~80% auto-maximize threshold so the
    // app opens in a resizable windowed state instead of being immediately forced full-screen.
    val isLinux = System.getProperty("os.name", "").lowercase().contains("linux")
    val ratio = if (isLinux) 0.82 else 0.92
    val width = minOf(1280, ((availableWidth * ratio).toInt()).coerceAtLeast(minOf(800, availableWidth)))
    val height = minOf(902, ((availableHeight * ratio).toInt()).coerceAtLeast(minOf(560, availableHeight)))
    return DpSize(width.dp, height.dp)
}

fun main() {
    // HiDPI: `sun.java2d.uiScale` has to exist before AWT's graphics environment initialises, so
    // the scale is computed here rather than inside the composition (no launcher arguments needed).
    applyComputedUiScale()
    // GNOME Shell and X11/XWayland window managers match windows and display their name in the
    // top panel using WM_CLASS. Set AWT's app class name before any window is created so GNOME
    // displays "DSH-Connect" instead of "com-labteto-dshmobile-desktop-MainKt".
    applyX11AppClassName("DSH-Connect")
    application {
        DesktopRuntime.installExceptionHandlers()
        // The Android app constructs the SessionStore at process start (Hilt injects it into
        // DshApplication), so it is already collecting connection state when the connection flips to
        // CONNECTED — and that transition is what starts the host streams and loads the session list.
        // The desktop port used to create the store lazily on the main screen, i.e. after the socket was
        // already up, so the transition was missed: connected, but an empty session drawer. Build it
        // here, before any connect can happen.
        runCatching { DesktopGraph.get(com.labteto.dshmobile.data.SessionStore::class.java) }
            .onFailure { DesktopRuntime.logEvent("eager SessionStore failed: ${it.javaClass.simpleName}: ${it.message}") }
            .onSuccess { DesktopRuntime.logEvent("SessionStore eagerly constructed") }
        val windowState = rememberWindowState(size = initialWindowSize())
        val closing = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
        val windowRef = remember { java.util.concurrent.atomic.AtomicReference<java.awt.Window?>(null) }
        val shutdownAndExit: () -> Unit = {
            if (closing.compareAndSet(false, true)) {
                runCatching { windowRef.get()?.isVisible = false }
                Thread({
                    runCatching {
                        DesktopGraph.getIfCreated(com.labteto.dshmobile.runtime.BuiltInHarnessHost::class.java)?.stopBlocking()
                    }
                    exitApplication()
                }, "dsh-window-close").start()
            }
        }
        val shortcutRouter = remember { ShortcutRouter() }
        Window(
            onCloseRequest = shutdownAndExit,
            title = "DSH Connect",
            state = windowState,
            icon = painterResource("dsh-res/icon.png"),
            // The caption bar is drawn by WindowChrome so it can follow the app palette and carry
            // slightly larger window buttons; an OS-drawn caption cannot do either.
            undecorated = true,
            resizable = true,
            onPreviewKeyEvent = { event ->
                if (com.labteto.dshmobile.ui.screens.main.DesktopTerminalFocus.active) {
                    false
                } else {
                    val shortcut = matchAppShortcut(
                        key = event.key,
                        ctrl = event.isCtrlPressed,
                        shift = event.isShiftPressed,
                        alt = event.isAltPressed,
                        meta = event.isMetaPressed,
                    )
                    if (shortcut != null) {
                        if (event.type == KeyEventType.KeyDown) shortcutRouter.post(shortcut)
                        true
                    } else {
                        false
                    }
                }
            },
        ) {
            windowRef.set(window)
            DesktopProviders(
                widthDp = windowState.size.width.value.toInt(),
                heightDp = windowState.size.height.value.toInt(),
                shortcutRouter = shortcutRouter,
            ) {
                WindowChrome(
                    window = window,
                    title = "DSH Connect",
                    onClose = shutdownAndExit,
                ) {
                    DesktopRoot(windowState.size)
                }
            }
        }
    }
}

/**
 * X11 / XWayland application class name: GNOME Shell, KDE, and other desktop environments match
 * windows to their `.desktop` launcher and display the application name in the top panel using
 * `WM_CLASS`.
 *
 * OpenJDK's `XToolkit` defaults `awtAppClassName` to the main class name with dots replaced by
 * hyphens (`com-labteto-dshmobile-desktop-MainKt`). Here we set it to `DSH-Connect` so GNOME
 * Shell's top bar displays `DSH-Connect` instead of the ugly class name.
 */
private fun applyX11AppClassName(name: String = "DSH-Connect") {
    if (!System.getProperty("os.name", "").lowercase().contains("linux")) return
    runCatching {
        val toolkit = java.awt.Toolkit.getDefaultToolkit()
        val xToolkitClass = Class.forName("sun.awt.X11.XToolkit")
        if (xToolkitClass.isInstance(toolkit)) {
            val field = xToolkitClass.getDeclaredField("awtAppClassName")
            runCatching {
                field.isAccessible = true
                field.set(null, name)
            }.onFailure {
                // If module boundary blocks setAccessible, fall back to Unsafe
                val unsafeClass = Class.forName("sun.misc.Unsafe")
                val theUnsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
                val unsafe = theUnsafeField.get(null)
                val staticFieldBase = unsafeClass.getMethod("staticFieldBase", java.lang.reflect.Field::class.java)
                val staticFieldOffset = unsafeClass.getMethod("staticFieldOffset", java.lang.reflect.Field::class.java)
                val putObject = unsafeClass.getMethod("putObject", Any::class.java, Long::class.javaPrimitiveType, Any::class.java)

                val base = staticFieldBase.invoke(unsafe, field)
                val offset = staticFieldOffset.invoke(unsafe, field) as Long
                putObject.invoke(unsafe, base, offset, name)
            }
            DesktopRuntime.logEvent("x11 wm_class: set to $name")
        }
    }.onFailure {
        DesktopRuntime.logEvent("x11 wm_class failed: ${it.javaClass.simpleName}: ${it.message}")
    }
}

@Composable
private fun DesktopRoot(windowSize: DpSize) {
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val graphicsScale = runCatching {
            if (java.awt.GraphicsEnvironment.isHeadless()) "headless"
            else java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
                .defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX.toString()
        }.getOrDefault("unknown")
        DesktopRuntime.logStartup(
            "pid=" + ProcessHandle.current().pid() +
                " window=${windowSize.width}x${windowSize.height} density=$density " +
                "os=${System.getProperty("os.name")} scale=$graphicsScale"
        )
    }
    AppRoot()
}

/**
 * Everything the ported UI needs from "the platform": the two Android-only composition locals,
 * the app language, and the ViewModelStore/lifecycle an Activity would otherwise provide. Shared
 * by the real window and by the offscreen render used to verify the port.
 */
@Composable
internal fun DesktopProviders(
    widthDp: Int,
    heightDp: Int,
    shortcutRouter: ShortcutRouter = remember { ShortcutRouter() },
    content: @Composable () -> Unit,
) {
    val owner = remember { DesktopWindowOwner() }
    val hostsStore = remember { DesktopGraph.get(HostsStore::class.java) }
    val settings by hostsStore.settings.collectAsState(initial = AppSettings())
    val effectiveLocale = remember(settings.localeOverride) {
        DshRes.applyLocaleOverride(settings.localeOverride)
    }
    val dshLocale = remember(settings.localeOverride) { DshRes.activeLocale }
    val layoutDirection = remember(effectiveLocale) {
        if (effectiveLocale.language.lowercase(Locale.ROOT) in setOf("ar", "ur", "he", "fa")) {
            LayoutDirection.Rtl
        } else {
            LayoutDirection.Ltr
        }
    }
    val configuration = remember(widthDp, heightDp, effectiveLocale) {
        Configuration().apply {
            screenWidthDp = widthDp
            screenHeightDp = heightDp
            orientation = if (heightDp > widthDp) {
                Configuration.ORIENTATION_PORTRAIT
            } else {
                Configuration.ORIENTATION_LANDSCAPE
            }
            locales = LocaleList(effectiveLocale)
        }
    }

    CompositionLocalProvider(
        LocalContext provides DesktopGraph.appContext(),
        LocalConfiguration provides configuration,
        LocalDshLocale provides dshLocale,
        LocalLayoutDirection provides layoutDirection,
        LocalShortcutRouter provides shortcutRouter,
        LocalViewModelStoreOwner provides owner,
        LocalLifecycleOwner provides owner,
    ) {
        content()
    }
}

/** One window = one ViewModelStore and one lifecycle, mirroring what an Activity provides. */
internal class DesktopWindowOwner : ViewModelStoreOwner, LifecycleOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    init {
        registry.currentState = Lifecycle.State.RESUMED
    }
}
