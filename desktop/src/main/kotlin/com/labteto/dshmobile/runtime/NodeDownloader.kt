package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.desktop.DesktopRuntime
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * Node provisioning for the desktop local harness.
 *
 * Priority (owner's decision): the system's `node` first, then a bundled copy under the runtime
 * directory (filled by the installer), then a download of the pinned Node version. On Linux the
 * harness runs inside a chroot rootfs which carries its own Node, so the download leg is
 * Windows-only; Linux falls back to the system Node and reports clearly when there is none.
 */
object NodeDownloader {

    /** The Node version the harness runtime is validated against (from the signed manifest). */
    const val NODE_VERSION = "24.22.3"

    private val isWindows: Boolean
        get() = System.getProperty("os.name", "").lowercase().contains("win")

    /** The official dist URL for the pinned Node archive on this platform. */
    fun nodeArchiveUrl(version: String = NODE_VERSION): String {
        val os = if (isWindows) "win" else "linux"
        val ext = if (isWindows) "zip" else "tar.xz"
        return "https://nodejs.org/dist/v$version/node-v$version-$os-x64.$ext"
    }

    /** A command-usable node: system name, bundled path, or a freshly downloaded path; null when none. */
    fun resolveNode(runtimeDir: File): String? {
        systemNode()?.let { return it }
        bundledNode(runtimeDir)?.let { return it }
        return downloadNode(runtimeDir)
    }

    /** The npm command to pair with [node], preferring an npm next to a downloaded/bundled node. */
    fun resolveNpm(runtimeDir: File, node: String): String {
        val base = when (node) {
            "node" -> "npm"
            "node.exe" -> "npm.cmd"
            else -> if (isWindows) "npm.cmd" else "npm"
        }
        if (node != "node" && node != "node.exe") {
            val sibling = File(File(node).parentFile, base)
            if (sibling.exists()) return sibling.absolutePath
        }
        return base
    }

    private fun systemNode(): String? {
        if (runSilently(listOf("node", "--version")) != null) return "node"
        if (isWindows && runSilently(listOf("node.exe", "--version")) != null) return "node.exe"
        return null
    }

    private fun bundledNode(runtimeDir: File): String? = listOf(
        File(runtimeDir, "bin/node"), File(runtimeDir, "bin/node.exe"),
        File(runtimeDir, "node/node"), File(runtimeDir, "node/node.exe"),
    ).firstOrNull { it.isFile }?.absolutePath

    private fun downloadNode(runtimeDir: File): String? {
        if (!isWindows) return null
        val url = nodeArchiveUrl()
        val dest = File(runtimeDir, "node-v$NODE_VERSION-win-x64.zip")
        DesktopRuntime.logEvent("local harness: downloading node from $url")
        return try {
            download(url, dest)
            val target = File(runtimeDir, "node").apply { mkdirs() }
            extractZip(dest, target)
            dest.delete()
            File(target, "node.exe").takeIf { it.isFile }?.absolutePath
        } catch (e: Exception) {
            DesktopRuntime.logEvent("local harness: node download failed: ${e.message}")
            null
        }
    }

    private fun download(url: String, dest: File) {
        dest.parentFile?.mkdirs()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 30_000
        conn.readTimeout = 300_000
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output) }
        }
    }

    private fun extractZip(zip: File, target: File) {
        ZipFile(zip).use { zf ->
            val prefix = zf.entries().asSequence().map { it.name }.firstOrNull()
                ?.substringBefore('/')?.plus("/") ?: ""
            for (entry in zf.entries()) {
                val name = entry.name.removePrefix(prefix)
                if (name.isEmpty()) continue
                val out = File(target, name)
                if (entry.isDirectory) {
                    out.mkdirs()
                    continue
                }
                out.parentFile?.mkdirs()
                zf.getInputStream(entry).use { input ->
                    FileOutputStream(out).use { output -> input.copyTo(output) }
                }
            }
        }
    }

    private fun runSilently(cmd: List<String>): String? = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (p.waitFor() == 0) out else null
    } catch (_: Exception) {
        null
    }
}
