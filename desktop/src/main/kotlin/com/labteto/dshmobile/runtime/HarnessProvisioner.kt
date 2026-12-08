package com.labteto.dshmobile.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.io.File
import java.net.HttpURLConnection
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Handles local Node + `@deepseek-ai/dsh` discovery, npm provisioning, launch command construction,
 * streaming subprocess output, and directory size accounting for [DesktopHarnessRuntime].
 */
internal class HarnessProvisioner(
    private val runtimeDir: File,
    private val onLog: (String) -> Unit,
    private val onProvisioningProcess: (Process?) -> Unit,
    private val onDownloadConnection: (HttpURLConnection?) -> Unit,
) {

    fun detectExistingInstall(): InstalledRuntime? {
        val dshEntry = findDshEntryJs() ?: return null
        val node = NodeDownloader.findExistingNode(runtimeDir) ?: return null
        onLog("local harness: found existing install (${dshEntry.absolutePath}, node=$node)")
        return InstalledRuntime(
            releaseId = "desktop",
            sequence = 0,
            harnessVersion = readInstalledDshVersion() ?: "installed",
            nodeVersion = ProcessUtils.runSilently(listOf(node, "--version"))?.removePrefix("v")
                ?: NodeDownloader.NODE_VERSION,
            baseId = "desktop",
            harnessId = "desktop",
        )
    }

    suspend fun ensureLocalNodeInstalled(
        onDownloadProgress: (DownloadProgress) -> Unit,
        onUnpacking: (UnpackProgress) -> Unit,
        onFailed: (RuntimeFailure) -> Unit,
    ): InstalledRuntime? {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        runtimeDir.mkdirs()
        onDownloadProgress(DownloadProgress(layer = "base", layerIndex = 0, layerCount = 2, bytesDone = 0, bytesTotal = 0))

        val node = NodeDownloader.resolveNode(
            runtimeDir = runtimeDir,
            onLog = onLog,
            onProgress = { done, total ->
                if (ctx.isActive) {
                    onDownloadProgress(
                        DownloadProgress(layer = "base", layerIndex = 0, layerCount = 2, bytesDone = done, bytesTotal = total),
                    )
                }
            },
            isCancelled = { !ctx.isActive },
            onConnection = onDownloadConnection,
        )
        ctx.ensureActive()
        if (node == null) {
            onLog("local harness: Node.js not found and download failed")
            onFailed(RuntimeFailure.LaunchFailed("Node.js not found"))
            return null
        }

        val nodeExe = NodeDownloader.nodeExecPath(node)
        val env = NodeDownloader.envWithNode(nodeExe)

        if (findDshEntryJs() == null) {
            onLog("local harness: installing @deepseek-ai/dsh@latest under ${runtimeDir.absolutePath}")
            onUnpacking(
                UnpackProgress(layer = "harness", layerIndex = 1, layerCount = 2, entriesDone = 0, entriesTotal = 0, bytesDone = 0),
            )
            val registries = listOf<String?>(null, NodeDownloader.NPM_MIRROR_REGISTRY)
            var lastCode = -1
            var lastTail = ""
            for ((attempt, registry) in registries.withIndex()) {
                ctx.ensureActive()
                if (attempt > 0) {
                    onLog("local harness: retrying npm install via mirror $registry")
                    // Give Windows file handles a moment to release, then clear partial node_modules.
                    delay(800)
                    ctx.ensureActive()
                    runCatching { File(runtimeDir, "node_modules").deleteRecursively() }
                }
                val npmCmd = NodeDownloader.npmInstallCommand(nodeExe, runtimeDir, "@deepseek-ai/dsh@latest", registry = registry)
                onLog("local harness: npm install -> ${npmCmd.joinToString(" ")}")
                val (code, tail) = runStreaming(npmCmd, "npm", extraEnv = env)
                ctx.ensureActive()
                lastCode = code
                lastTail = tail
                if (code == 0 && findDshEntryJs() != null) break
            }
            ctx.ensureActive()
            if (lastCode != 0 || findDshEntryJs() == null) {
                onLog("local harness: npm install failed (exit $lastCode)")
                onFailed(RuntimeFailure.LaunchFailed("npm install failed (exit $lastCode)\n${lastTail.takeLast(2000)}"))
                return null
            }
        }

        val harnessVersion = readInstalledDshVersion() ?: "latest"
        val nodeVersion = ProcessUtils.runSilently(listOf(nodeExe, "--version"))?.removePrefix("v")
            ?: NodeDownloader.NODE_VERSION
        return InstalledRuntime(
            releaseId = "desktop",
            sequence = 0,
            harnessVersion = harnessVersion,
            nodeVersion = nodeVersion,
            baseId = "desktop",
            harnessId = "desktop",
        )
    }

    fun harnessCommand(port: Int): Pair<List<String>, Map<String, String>>? {
        val node = NodeDownloader.findExistingNode(runtimeDir) ?: return null
        val entryJs = findDshEntryJs() ?: return null
        val cmd = listOf(node, entryJs.absolutePath, "web", "--no-open", "--port", port.toString())
        return cmd to NodeDownloader.envWithNode(node)
    }

    /** Locate `@deepseek-ai/dsh`'s JS entry (`lib/bin.js`) in [runtimeDir] or app install dir. */
    fun findDshEntryJs(): File? {
        val roots = buildList {
            add(runtimeDir)
            ProcessUtils.appInstallDir()?.let {
                add(it)
                it.parentFile?.let { parent -> add(parent) }
            }
        }
        for (root in roots) {
            val pkgDir = File(root, "node_modules/@deepseek-ai/dsh")
            val direct = File(pkgDir, "lib/bin.js")
            if (direct.isFile) return direct
            val alt = File(pkgDir, "bin/dsh.js")
            if (alt.isFile) return alt
        }
        return null
    }

    fun readInstalledDshVersion(): String? {
        val pkgJson = findDshEntryJs()?.parentFile?.parentFile?.let { File(it, "package.json") } ?: return null
        if (!pkgJson.isFile) return null
        return runCatching {
            PACKAGE_VERSION_REGEX.find(pkgJson.readText())?.groupValues?.get(1)
        }.getOrNull()
    }

    fun runStreaming(
        cmd: List<String>,
        tag: String,
        extraEnv: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        runtimeDir.mkdirs()
        return try {
            val pb = ProcessBuilder(cmd).directory(runtimeDir).redirectErrorStream(true)
            if (extraEnv.isNotEmpty()) pb.environment().putAll(extraEnv)
            val p = pb.start()
            onProvisioningProcess(p)
            val tail = StringBuilder()
            p.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    onLog("[$tag] $line")
                    synchronized(tail) {
                        tail.append(line).append('\n')
                        if (tail.length > 16_000) tail.delete(0, tail.length - 12_000)
                    }
                    line = reader.readLine()
                }
            }
            val code = p.waitFor()
            onProvisioningProcess(null)
            code to tail.toString()
        } catch (e: Exception) {
            onProvisioningProcess(null)
            onLog("[$tag] failed: ${e.message}")
            -1 to (e.message ?: e.javaClass.simpleName)
        }
    }

    fun currentUidGid(): Pair<Int, Int> {
        var uid = 1000
        var gid = 1000
        runCatching {
            File("/proc/self/status").readLines().forEach { line ->
                when {
                    line.startsWith("Uid:") -> uid = line.substringAfter("Uid:").trim().split(WHITESPACE_REGEX).firstOrNull()?.toIntOrNull() ?: uid
                    line.startsWith("Gid:") -> gid = line.substringAfter("Gid:").trim().split(WHITESPACE_REGEX).firstOrNull()?.toIntOrNull() ?: gid
                }
            }
        }
        return uid to gid
    }

    fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        val rootPath = dir.toPath()
        if (Files.isSymbolicLink(rootPath)) return 0L
        if (dir.isFile) return dir.length()
        var total = 0L
        runCatching {
            Files.walkFileTree(
                rootPath,
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (!attrs.isSymbolicLink && attrs.isRegularFile) {
                            total += attrs.size()
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult =
                        FileVisitResult.CONTINUE
                },
            )
        }
        return total
    }

    private companion object {
        val PACKAGE_VERSION_REGEX = Regex(""""version"\s*:\s*"([^"]+)"""")
        val WHITESPACE_REGEX = Regex("""\s+""")
    }
}
