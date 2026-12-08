package com.labteto.dshmobile.ui.voice

import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.runtime.ProcessUtils
import com.sun.jna.Platform
import java.io.File

/**
 * Discovers the `sherpa-onnx-offline` binary and model directory across bundled, app-data,
 * AppImage, `.deb`, and system paths, and builds the model-specific CLI invocation.
 */
internal object SherpaLocator {

    fun findSherpaBinary(): String? {
        val isWin = Platform.isWindows()
        val ext = if (isWin) ".exe" else ""
        val javaHome = System.getProperty("java.home")?.takeIf { it.isNotBlank() }?.let(::File)
        val installDir = ProcessUtils.appInstallDir()
        val appDir = System.getenv("APPDIR")?.let(::File)
        val candidates = buildList {
            if (javaHome != null) {
                add(File(javaHome, "sherpa-onnx/sherpa-onnx-offline$ext"))
                add(File(javaHome.parentFile, "runtime/sherpa-onnx/sherpa-onnx-offline$ext"))
            }
            if (installDir != null) {
                add(File(installDir, "runtime/sherpa-onnx/sherpa-onnx-offline$ext"))
                add(File(installDir, "sherpa-onnx/sherpa-onnx-offline$ext"))
            }
            if (appDir != null) {
                add(File(appDir, "usr/lib/dsh-connect/sherpa-onnx/sherpa-onnx-offline"))
            }
            add(File("/opt/dsh-connect/sherpa-onnx/sherpa-onnx-offline"))
            add(File(DesktopRuntime.appDataDir, "runtime/sherpa-onnx/sherpa-onnx-offline$ext"))
            add(File(DesktopRuntime.appDataDir, "runtime/sherpa-onnx/sherpa-onnx$ext"))
            add(File(DesktopRuntime.appDataDir, "runtime/bin/sherpa-onnx-offline$ext"))
            add(File(DesktopRuntime.appDataDir, "sherpa-onnx-offline$ext"))
            add(File(DesktopRuntime.appDataDir, "sherpa-onnx$ext"))
            add(File(System.getProperty("user.dir", "."), "runtime/sherpa-onnx/sherpa-onnx-offline$ext"))
            add(File(System.getProperty("user.dir", "."), "sherpa-onnx-offline$ext"))
            add(File("/usr/local/bin/sherpa-onnx-offline"))
            add(File("/usr/bin/sherpa-onnx-offline"))
            add(File("/usr/local/bin/sherpa-onnx"))
            add(File("/usr/bin/sherpa-onnx"))
        }
        for (c in candidates) {
            if (c.isFile && (isWin || c.canExecute())) return c.absolutePath
        }
        val pathEnv = System.getenv("PATH") ?: System.getenv("Path") ?: ""
        val pathDirs = pathEnv.split(File.pathSeparator).filter { it.isNotBlank() }.map(::File)
        for (cmd in listOf("sherpa-onnx-offline$ext", "sherpa-onnx$ext")) {
            for (dir in pathDirs) {
                val f = File(dir, cmd)
                if (f.isFile && (isWin || f.canExecute())) return f.absolutePath
            }
        }
        return null
    }

    fun findSherpaModelDir(): File? {
        val javaHome = System.getProperty("java.home")?.takeIf { it.isNotBlank() }?.let(::File)
        val installDir = ProcessUtils.appInstallDir()
        val appDir = System.getenv("APPDIR")?.let(::File)
        val rootDirs = buildList {
            if (javaHome != null) {
                add(File(javaHome, "sherpa-onnx/models"))
                add(File(javaHome.parentFile, "runtime/sherpa-onnx/models"))
            }
            if (installDir != null) {
                add(File(installDir, "runtime/sherpa-onnx/models"))
                add(File(installDir, "sherpa-onnx/models"))
            }
            if (appDir != null) {
                add(File(appDir, "usr/lib/dsh-connect/sherpa-onnx/models"))
            }
            add(File("/opt/dsh-connect/sherpa-onnx/models"))
            add(File(DesktopRuntime.appDataDir, "runtime/sherpa-onnx/models"))
            add(File(DesktopRuntime.appDataDir, "runtime/models"))
            add(File(DesktopRuntime.appDataDir, "models"))
            add(File(System.getProperty("user.dir", "."), "runtime/sherpa-onnx/models"))
            add(File(System.getProperty("user.dir", "."), "models"))
            add(File("/usr/share/sherpa-onnx/models"))
            add(File("/usr/local/share/sherpa-onnx/models"))
        }
        for (dir in rootDirs) {
            if (!dir.isDirectory) continue
            if (File(dir, "tokens.txt").isFile) return dir
            val sub = dir.listFiles { f -> f.isDirectory } ?: continue
            for (s in sub) {
                if (File(s, "tokens.txt").isFile) return s
            }
        }
        return null
    }

    fun buildSherpaCommand(
        bin: String,
        modelDir: File?,
        wavFile: File,
        language: String?,
        threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
    ): List<String> {
        val args = mutableListOf(bin, "--num-threads=$threads")
        if (modelDir != null) {
            val tokens = File(modelDir, "tokens.txt")
            val encoder = File(modelDir, "encoder.onnx")
            val decoder = File(modelDir, "decoder.onnx")
            val joiner = File(modelDir, "joiner.onnx")
            val model = File(modelDir, "model.onnx")
            val modelInt8 = File(modelDir, "model.int8.onnx")
            val effectiveModel = if (model.isFile) model else modelInt8

            when {
                tokens.isFile && encoder.isFile && decoder.isFile && joiner.isFile -> {
                    args += listOf(
                        "--tokens=${tokens.absolutePath}",
                        "--encoder=${encoder.absolutePath}",
                        "--decoder=${decoder.absolutePath}",
                        "--joiner=${joiner.absolutePath}",
                    )
                }
                tokens.isFile && effectiveModel.isFile -> {
                    val isSenseVoice = modelDir.name.contains("sense-voice", ignoreCase = true) ||
                        tokens.bufferedReader(Charsets.UTF_8).use { br ->
                            (1..15).any { br.readLine()?.contains("▁") == true }
                        } ||
                        tokens.readText(Charsets.UTF_8).contains("<|zh|>")
                    if (isSenseVoice) {
                        args += listOf(
                            "--tokens=${tokens.absolutePath}",
                            "--sense-voice-model=${effectiveModel.absolutePath}",
                            "--sense-voice-language=${SherpaOutputParser.mapSenseVoiceLanguage(language)}",
                            "--sense-voice-use-itn=true",
                        )
                    } else {
                        args += listOf(
                            "--tokens=${tokens.absolutePath}",
                            "--paraformer=${effectiveModel.absolutePath}",
                        )
                    }
                }
            }
        }
        args += wavFile.absolutePath
        return args
    }
}
