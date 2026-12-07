package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.desktop.DesktopRuntime
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * Node provisioning for the desktop local harness (Windows & Linux).
 *
 * Priority: system `node` (>= 24.9.0) -> bundled copy (install dir or runtime dir) -> downloaded
 * Node 24 archive (`.zip` on Windows, `.tar.xz`/`.tar.gz` on Linux for `x64`/`arm64`).
 */
object NodeDownloader {

    const val NODE_VERSION = "24.22.3"
    const val MIN_NODE_MAJOR = 24
    const val MIN_NODE_MINOR = 9
    const val NPM_MIRROR_REGISTRY = "https://registry.npmmirror.com"

    private val isWindows: Boolean
        get() = System.getProperty("os.name", "").lowercase().contains("win")

    private fun nodeArch(): String {
        val arch = System.getProperty("os.arch", "").lowercase()
        return if (arch.contains("aarch64") || arch.contains("arm64")) "arm64" else "x64"
    }

    private fun hasXz(): Boolean =
        !isWindows && runSilently(listOf("sh", "-c", "command -v xz"))?.isNotBlank() == true

    fun nodeArchiveUrls(version: String = NODE_VERSION, extOverride: String? = null): List<String> {
        val os = if (isWindows) "win" else "linux"
        val arch = nodeArch()
        val ext = extOverride ?: if (isWindows) "zip" else "tar.xz"
        val file = "node-v$version-$os-$arch.$ext"
        return listOf(
            "https://nodejs.org/dist/v$version/$file",
            "https://npmmirror.com/mirrors/node/v$version/$file",
        )
    }

    fun isNodeVersionSupported(versionOutput: String?): Boolean {
        val m = Regex("""v?(\d+)\.(\d+)\.(\d+)""").find(versionOutput.orEmpty()) ?: return false
        val major = m.groupValues[1].toIntOrNull() ?: return false
        val minor = m.groupValues[2].toIntOrNull() ?: return false
        return major > MIN_NODE_MAJOR || (major == MIN_NODE_MAJOR && minor >= MIN_NODE_MINOR)
    }

    /** Locate an already-available node (system >= 24.9.0 or bundled) without downloading anything. */
    fun findExistingNode(runtimeDir: File): String? {
        systemNode()?.let { return it }
        bundledNode(runtimeDir)?.let { return it }
        return null
    }

    /** System node (>= 24.9.0) first, then bundled copy, then download (Windows). */
    fun resolveNode(
        runtimeDir: File,
        onLog: (String) -> Unit = { DesktopRuntime.logEvent(it) },
        onProgress: (bytesDone: Long, bytesTotal: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
        onConnection: (HttpURLConnection?) -> Unit = {},
    ): String? {
        if (isCancelled()) throw CancellationException("Node resolution cancelled")
        systemNode(onLog)?.let {
            onLog("local harness: using system node ($it)")
            return it
        }
        bundledNode(runtimeDir)?.let {
            onLog("local harness: using bundled node ($it)")
            return it
        }
        return downloadNode(runtimeDir, onLog, onProgress, isCancelled, onConnection)
    }

    /** The npm command to pair with [node], preferring an npm next to a downloaded/bundled node. */
    fun resolveNpm(runtimeDir: File, node: String): String {
        val base = when {
            node == "node" -> if (isWindows) "npm.cmd" else "npm"
            node == "node.exe" -> "npm.cmd"
            isWindows -> "npm.cmd"
            else -> "npm"
        }
        if (node != "node" && node != "node.exe") {
            val sibling = File(File(node).parentFile, base)
            if (sibling.exists()) return sibling.absolutePath
        }
        return base
    }

    /** Environment overrides ensuring [node]'s directory is at the front of PATH. */
    fun envWithNode(node: String): Map<String, String> {
        if (node == "node" || node == "node.exe") return emptyMap()
        val parent = File(node).parentFile?.absolutePath ?: return emptyMap()
        val currentPath = System.getenv("PATH") ?: System.getenv("Path") ?: ""
        val sep = File.pathSeparator
        val merged = if (currentPath.isBlank()) parent else "$parent$sep$currentPath"
        return if (isWindows) mapOf("PATH" to merged, "Path" to merged) else mapOf("PATH" to merged)
    }

    /** Best-effort app installation directory (parent of `lib/` containing desktop.jar). */
    fun appInstallDir(): File? = runCatching {
        val loc = NodeDownloader::class.java.protectionDomain?.codeSource?.location?.toURI() ?: return@runCatching null
        val jarOrDir = File(loc)
        val libDir = if (jarOrDir.isFile) jarOrDir.parentFile else jarOrDir
        if (libDir?.name == "lib") libDir.parentFile else libDir
    }.getOrNull()

    /**
     * The absolute node executable. A bare `node` is resolved through `process.execPath`, which is
     * the only reliable way to find the real install (nvm/fnm/Program Files alike).
     */
    fun nodeExecPath(node: String): String {
        if (node != "node" && node != "node.exe") return node
        val reported = runSilently(listOf(node, "-e", "process.stdout.write(process.execPath)"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() && File(it).isFile }
        return reported ?: node
    }

    /** npm's CLI entry next to [nodeExe]. Running it with node avoids `npm.cmd` + cmd.exe entirely. */
    fun npmCliJs(nodeExe: String): File? {
        val dir = File(nodeExe).parentFile ?: return null
        val candidates = listOf(
            File(dir, "node_modules/npm/bin/npm-cli.js"),
            File(dir, "../lib/node_modules/npm/bin/npm-cli.js"),
            File(dir, "../node_modules/npm/bin/npm-cli.js"),
        )
        return candidates.map { it.canonicalFile }.firstOrNull { it.isFile }
    }

    /**
     * `npm install --prefix <runtimeDir> <pkg>`, expressed so that it runs on Windows without a
     * shell: `node npm-cli.js …` when the CLI ships next to node, `cmd /c npm.cmd …` as fallback.
     */
    fun npmInstallCommand(
        nodeExe: String,
        runtimeDir: File,
        pkg: String,
        registry: String? = null,
    ): List<String> {
        val args = buildList {
            add("install")
            add("--prefix")
            add(runtimeDir.absolutePath)
            add("--no-audit")
            add("--no-fund")
            add("--fetch-retries=5")
            add("--fetch-retry-mintimeout=2000")
            add("--fetch-retry-maxtimeout=20000")
            if (registry != null) add("--registry=$registry")
            add(pkg)
        }
        npmCliJs(nodeExe)?.let { cli -> return listOf(nodeExe, cli.absolutePath) + args }
        return if (isWindows) listOf("cmd", "/c", "npm.cmd") + args else listOf("npm") + args
    }

    private fun systemNode(onLog: ((String) -> Unit)? = null): String? {
        val candidates = if (isWindows) {
            listOf("node", "node.exe")
        } else {
            listOf("node", "/usr/local/bin/node", "/usr/bin/node")
        }
        var sawUnsupported = false
        for (cmd in candidates) {
            if (!isWindows && cmd.startsWith("/") && !File(cmd).canExecute()) continue
            val ver = runSilently(listOf(cmd, "--version")) ?: continue
            if (isNodeVersionSupported(ver)) {
                val execPath = nodeExecPath(cmd)
                val hasNpm = npmCliJs(execPath) != null ||
                    runSilently(if (isWindows) listOf("cmd", "/c", "npm.cmd", "--version") else listOf("npm", "--version")) != null
                if (hasNpm) return cmd
                onLog?.invoke("local harness: system $cmd ($ver) has no usable npm; falling back to bundled/downloaded Node $NODE_VERSION")
                continue
            }
            if (!sawUnsupported) {
                sawUnsupported = true
                onLog?.invoke("local harness: system $cmd ($ver) is older than required >=$MIN_NODE_MAJOR.$MIN_NODE_MINOR.0; falling back to Node $NODE_VERSION")
            }
        }
        return null
    }

    private fun bundledNode(runtimeDir: File): String? {
        val dirs = buildList {
            add(runtimeDir)
            appInstallDir()?.let {
                add(it)
                it.parentFile?.let { parent -> add(parent) }
            }
        }
        val relPaths = if (isWindows) {
            listOf("node/node.exe", "bin/node.exe", "runtime/node/node.exe")
        } else {
            listOf("node/bin/node", "node/node", "bin/node", "runtime/node/bin/node")
        }
        for (dir in dirs) {
            for (rel in relPaths) {
                val f = File(dir, rel)
                if (f.isFile && (isWindows || f.canExecute())) return f.absolutePath
            }
        }
        return null
    }

    private fun downloadNode(
        runtimeDir: File,
        onLog: (String) -> Unit,
        onProgress: (bytesDone: Long, bytesTotal: Long) -> Unit,
        isCancelled: () -> Boolean,
        onConnection: (HttpURLConnection?) -> Unit,
    ): String? {
        runtimeDir.mkdirs()
        val arch = nodeArch()
        val ext = if (isWindows) "zip" else if (hasXz()) "tar.xz" else "tar.gz"
        val os = if (isWindows) "win" else "linux"
        val dest = File(runtimeDir, "node-v$NODE_VERSION-$os-$arch.$ext")
        val target = File(runtimeDir, "node")
        val staging = File(runtimeDir, "node.tmp")
        val expectedRel = if (isWindows) "node.exe" else "bin/node"

        for (url in nodeArchiveUrls(NODE_VERSION, extOverride = ext)) {
            if (isCancelled()) throw CancellationException("Node download cancelled")
            onLog("local harness: downloading Node.js $NODE_VERSION ($os-$arch) from $url")
            try {
                dest.delete()
                staging.deleteRecursively()
                download(url, dest, onProgress, isCancelled, onConnection)
                if (isCancelled()) throw CancellationException("Node download cancelled")
                onLog("local harness: extracting Node.js archive")
                staging.mkdirs()
                if (isWindows) {
                    extractZip(dest, staging, isCancelled)
                } else {
                    extractTar(dest, staging, isXz = ext == "tar.xz", isCancelled = isCancelled)
                }
                dest.delete()
                val stagedExe = File(staging, expectedRel)
                if (!stagedExe.isFile) {
                    staging.deleteRecursively()
                    throw IllegalStateException("$expectedRel missing after archive extraction")
                }
                if (target.exists()) target.deleteRecursively()
                if (!staging.renameTo(target)) {
                    if (isWindows) {
                        staging.copyRecursively(target, overwrite = true)
                        staging.deleteRecursively()
                    } else {
                        // Preserve symlinks (e.g. bin/npm -> ../lib/node_modules/npm/bin/npm-cli.js)
                        java.nio.file.Files.move(staging.toPath(), target.toPath())
                    }
                }
                val exe = File(target, expectedRel).takeIf { it.isFile && (isWindows || it.canExecute()) }?.absolutePath
                if (exe != null) return exe
            } catch (e: CancellationException) {
                runCatching { dest.delete() }
                runCatching { staging.deleteRecursively() }
                throw e
            } catch (e: Exception) {
                runCatching { dest.delete() }
                runCatching { staging.deleteRecursively() }
                if (isCancelled()) throw CancellationException("Node download cancelled")
                onLog("local harness: node download failed from $url: ${e.message}")
            }
        }
        return null
    }

    private fun extractTar(archive: File, target: File, isXz: Boolean, isCancelled: () -> Boolean) {
        val flag = if (isXz) "-xJf" else "-xzf"
        val proc = ProcessBuilder(
            "tar", flag, archive.absolutePath, "--strip-components=1", "-C", target.absolutePath,
        ).redirectErrorStream(true).start()
        val output = StringBuilder()
        val reader = Thread({
            runCatching {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                    output.append(r.readText())
                }
            }
        }, "dsh-node-tar-reader").apply {
            isDaemon = true
            start()
        }
        while (proc.isAlive) {
            if (isCancelled()) {
                runCatching { proc.destroyForcibly() }
                throw CancellationException("Node extract cancelled")
            }
            Thread.sleep(50)
        }
        runCatching { reader.join(1_000L) }
        if (proc.exitValue() != 0) {
            throw java.io.IOException("tar extraction failed (exit ${proc.exitValue()}): ${output.toString().takeLast(500)}")
        }
    }

    private fun download(
        url: String,
        dest: File,
        onProgress: (Long, Long) -> Unit,
        isCancelled: () -> Boolean,
        onConnection: (HttpURLConnection?) -> Unit,
    ) {
        dest.parentFile?.mkdirs()
        val conn = URL(url).openConnection() as HttpURLConnection
        onConnection(conn)
        try {
            if (isCancelled()) throw CancellationException("Node download cancelled")
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 30_000
            conn.readTimeout = 300_000
            val code = conn.responseCode
            if (code !in 200..299) {
                throw java.io.IOException("HTTP $code from $url")
            }
            val total = conn.contentLengthLong.coerceAtLeast(0L)
            var done = 0L
            var lastEmit = 0L
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelled()) throw CancellationException("Node download cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 200L || done == total) {
                            lastEmit = now
                            onProgress(done, total)
                        }
                    }
                }
            }
        } finally {
            onConnection(null)
            conn.disconnect()
        }
    }

    private fun extractZip(zip: File, target: File, isCancelled: () -> Boolean) {
        val targetCanonical = target.canonicalFile.toPath()
        ZipFile(zip).use { zf ->
            val prefix = zf.entries().asSequence().map { it.name }.firstOrNull()
                ?.substringBefore('/')?.plus("/") ?: ""
            for (entry in zf.entries()) {
                if (isCancelled()) throw CancellationException("Node extract cancelled")
                val name = entry.name.removePrefix(prefix)
                if (name.isEmpty()) continue
                val out = File(target, name)
                val outCanonical = out.canonicalFile.toPath()
                if (!outCanonical.startsWith(targetCanonical)) {
                    throw java.io.IOException("Blocked zip-slip entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    out.mkdirs()
                    continue
                }
                out.parentFile?.mkdirs()
                zf.getInputStream(entry).use { input ->
                    FileOutputStream(out).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelled()) throw CancellationException("Node extract cancelled")
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                        }
                    }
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
