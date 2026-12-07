package com.labteto.dshmobile.ui.voice

import android.content.Context
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.EventQueue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

/**
 * Desktop speech recognition engine powered by Sherpa-ONNX with native fallback on Windows.
 *
 * Records audio using standard Java Sound API (16 kHz, 16-bit mono PCM) while computing real-time
 * RMS volume levels for UI pulsation and wave bars. Invokes sherpa-onnx for offline speech recognition.
 * On Windows, if sherpa-onnx is not installed, it gracefully triggers native Windows Voice Typing (Win+H).
 */
class DesktopSherpaSpeechEngine(
    @Suppress("UNUSED_PARAMETER") private val context: Context,
) : SpeechEngine {

    override val available: Boolean = true

    private class TakeSession {
        val stopped = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        val recordingLine = AtomicReference<TargetDataLine?>()
        val recordingThread = AtomicReference<Thread?>()
        val activeProcess = AtomicReference<Process?>()

        fun stopListening() {
            if (stopped.compareAndSet(false, true)) {
                // Only stop capture here; let the recorder thread drain remaining buffered tail audio
                // and close the line cleanly on its own thread (no dropped tail words, no close race).
                recordingLine.get()?.let { line -> runCatching { line.stop() } }
            }
        }

        fun cancel() {
            stopped.set(true)
            cancelled.set(true)
            recordingLine.getAndSet(null)?.let { line ->
                runCatching { line.stop() }
                runCatching { line.flush() }
                runCatching { line.close() }
            }
            recordingThread.getAndSet(null)?.interrupt()
            activeProcess.getAndSet(null)?.let { p ->
                runCatching { p.descendants().forEach { it.destroyForcibly() } }
                runCatching { p.destroyForcibly() }
            }
        }
    }

    private val currentTake = AtomicReference<TakeSession?>()

    init {
        // Sweep any orphan temp WAV files left by an earlier crash or forced exit.
        Thread({ sweepStaleWavFiles() }, "dsh-sherpa-wav-sweep").apply {
            isDaemon = true
            start()
        }
    }

    override fun start(language: String?, listener: SpeechListener) {
        val take = TakeSession()
        currentTake.getAndSet(take)?.cancel()

        val targetFormat = AudioFormat(16000.0f, 16, 1, true, false)
        val thread = Thread({
            if (take.cancelled.get()) return@Thread
            sweepStaleWavFiles()

            // Resolve binary and model upfront so we never record audio only to discard it.
            val sherpaBin = findSherpaBinary()
            val modelDir = if (sherpaBin != null) findSherpaModelDir() else null
            DesktopRuntime.logEvent("desktop speech: resolved bin=$sherpaBin modelDir=${modelDir?.absolutePath} os=${System.getProperty("os.name")} arch=${System.getProperty("os.arch")}")
            if (take.cancelled.get()) return@Thread

            if (sherpaBin == null || modelDir == null) {
                if (Platform.isWindows()) {
                    DesktopRuntime.logEvent("desktop speech: sherpa-onnx unavailable on Windows (bin=$sherpaBin, model=$modelDir); triggering native Windows Voice Typing (Win+H)")
                    triggerWindowsVoiceTyping()
                    EventQueue.invokeLater {
                        if (!take.cancelled.get()) listener.onResults(emptyList())
                    }
                } else {
                    DesktopRuntime.logEvent("desktop speech: sherpa-onnx unavailable (bin=$sherpaBin, model=$modelDir)")
                    EventQueue.invokeLater {
                        if (!take.cancelled.get()) listener.onProblem(DictationProblem.Service)
                    }
                }
                return@Thread
            }

            val opened = openMicrophoneLine()
            if (opened == null) {
                DesktopRuntime.logEvent("desktop speech engine: cannot open microphone target data line")
                EventQueue.invokeLater {
                    if (!take.cancelled.get()) listener.onProblem(DictationProblem.Audio)
                }
                return@Thread
            }
            val (line, captureFormat) = opened
            if (take.cancelled.get()) {
                runCatching { line.stop() }
                runCatching { line.close() }
                return@Thread
            }
            take.recordingLine.set(line)

            // Notify listener that engine is ready and listening
            EventQueue.invokeLater {
                if (!take.cancelled.get()) listener.onReady()
            }

            val pcmOut = ByteArrayOutputStream()
            val frameSize = captureFormat.frameSize.coerceAtLeast(2)
            val buffer = ByteArray((1024 / frameSize).coerceAtLeast(1) * frameSize)
            val maxRawBytes = (captureFormat.sampleRate.toLong() * frameSize * MAX_RECORDING_SECONDS)
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            try {
                while (!take.stopped.get() && !take.cancelled.get() && line.isOpen) {
                    val avail = line.available()
                    if (avail < frameSize) {
                        Thread.sleep(10)
                        continue
                    }
                    val alignedAvail = (avail / frameSize) * frameSize
                    val toRead = minOf(buffer.size, alignedAvail)
                    val read = line.read(buffer, 0, toRead)
                    if (read > 0) {
                        pcmOut.write(buffer, 0, read)
                        val fraction = calculateRmsLevel(buffer, read)
                        // DictationController normalizes rmsDb in [-2f, 10f] via (rmsDb + 2f) / 12f
                        val rmsDb = -2f + fraction * 12f
                        EventQueue.invokeLater {
                            if (!take.stopped.get() && !take.cancelled.get()) listener.onLevel(rmsDb)
                        }
                        if (pcmOut.size() >= maxRawBytes) {
                            DesktopRuntime.logEvent("desktop speech: reached ${MAX_RECORDING_SECONDS}s capture cap; auto-stopping")
                            take.stopListening()
                            EventQueue.invokeLater {
                                if (!take.cancelled.get()) listener.onEndOfSpeech()
                            }
                            break
                        }
                    }
                }
                // Drain any remaining buffered tail audio after stopListening() so final syllables aren't clipped.
                if (take.stopped.get() && !take.cancelled.get() && line.isOpen) {
                    var drained = 0
                    val maxDrain = 64 * 1024
                    while (drained < maxDrain && !take.cancelled.get() && line.isOpen) {
                        val avail = line.available()
                        if (avail < frameSize) break
                        val toRead = minOf(buffer.size, (avail / frameSize) * frameSize, maxDrain - drained)
                        if (toRead <= 0) break
                        val read = line.read(buffer, 0, toRead)
                        if (read <= 0) break
                        pcmOut.write(buffer, 0, read)
                        drained += read
                    }
                }
            } catch (_: Exception) {
            } finally {
                take.recordingLine.compareAndSet(line, null)
                runCatching { line.stop() }
                runCatching { line.close() }
                if (!take.cancelled.get()) {
                    val rawBytes = pcmOut.toByteArray()
                    val preprocessed = preprocessTo16kMono(rawBytes, captureFormat)
                    val pcmBytes = preprocessed.pcmBytes
                    DesktopRuntime.logEvent(
                        "desktop speech: captured raw=${rawBytes.size}B pcm16k=${pcmBytes.size}B " +
                            "peak=${preprocessed.peak} speechRms=${"%.0f".format(preprocessed.speechRms)} " +
                            "noiseRms=${"%.0f".format(preprocessed.noiseRms)} gain=${"%.2f".format(preprocessed.gain)} " +
                            "ch=${preprocessed.channelMode} fmt=$captureFormat",
                    )
                    if (pcmBytes.isNotEmpty() && isEffectiveSpeech(pcmBytes, preprocessed.peak, preprocessed.activeSamples)) {
                        processAudioWithSherpa(take, sherpaBin, modelDir, pcmBytes, targetFormat, language, listener)
                    } else {
                        DesktopRuntime.logEvent(
                            "desktop speech: audio was silent or below speech energy threshold " +
                                "(raw=${rawBytes.size}, peak=${preprocessed.peak}, active=${preprocessed.activeSamples})",
                        )
                        EventQueue.invokeLater {
                            if (!take.cancelled.get()) listener.onProblem(DictationProblem.NoMatch)
                        }
                    }
                }
            }
        }, "dsh-desktop-sherpa-recorder")

        take.recordingThread.set(thread)
        thread.isDaemon = true
        thread.start()
    }

    override fun stopListening() {
        currentTake.get()?.stopListening()
    }

    override fun cancel() {
        currentTake.getAndSet(null)?.cancel()
    }

    override fun release() {
        cancel()
    }

    private fun calculateRmsLevel(buffer: ByteArray, bytesRead: Int): Float {
        val evenBytes = bytesRead and 1.inv()
        val samples = evenBytes / 2
        if (samples <= 0) return 0f
        var mean = 0.0
        for (i in 0 until evenBytes step 2) {
            val sample = ((buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)).toShort().toDouble()
            mean += sample
        }
        mean /= samples
        var sum = 0.0
        for (i in 0 until evenBytes step 2) {
            val sample = ((buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)).toShort().toDouble() - mean
            sum += sample * sample
        }
        val rms = Math.sqrt(sum / samples)
        return (rms / 32768.0 * 3.5).coerceIn(0.0, 1.0).toFloat()
    }

    private fun processAudioWithSherpa(
        take: TakeSession,
        sherpaBin: String,
        modelDir: File,
        pcmData: ByteArray,
        format: AudioFormat,
        language: String?,
        listener: SpeechListener,
    ) {
        val wavFile = selectTempWavFile()
        var startedProc: Process? = null
        try {
            if (take.cancelled.get()) return
            writeWavFile(wavFile, pcmData, format)
            runCatching { wavFile.deleteOnExit() }
            val cmd = buildSherpaCommand(sherpaBin, modelDir, wavFile, language)
            DesktopRuntime.logEvent("desktop speech: running ${cmd.joinToString(" ")}")
            val pb = ProcessBuilder(cmd)
            File(sherpaBin).parentFile?.let { binDir ->
                pb.directory(binDir)
                if (Platform.isWindows()) {
                    val pathKey = pb.environment().keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "Path"
                    val prev = pb.environment()[pathKey].orEmpty()
                    val extra = buildList {
                        add(binDir.absolutePath)
                        System.getProperty("java.home")?.takeIf { it.isNotBlank() }?.let { jh ->
                            val jreBin = File(jh, "bin")
                            if (jreBin.isDirectory) add(jreBin.absolutePath)
                        }
                    }
                    pb.environment()[pathKey] = (extra + listOf(prev).filter { it.isNotEmpty() }).joinToString(File.pathSeparator)
                } else {
                    val prev = pb.environment()["LD_LIBRARY_PATH"].orEmpty()
                    pb.environment()["LD_LIBRARY_PATH"] = if (prev.isEmpty()) binDir.absolutePath else "${binDir.absolutePath}:$prev"
                }
            }
            val proc = pb.start()
            startedProc = proc
            take.activeProcess.set(proc)
            if (take.cancelled.get()) {
                runCatching { proc.descendants().forEach { it.destroyForcibly() } }
                runCatching { proc.destroyForcibly() }
                return
            }

            val stdoutBuf = StringBuilder()
            val stderrBuf = StringBuilder()
            val stdoutThread = Thread({
                runCatching {
                    proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        stdoutBuf.append(reader.readText())
                    }
                }
            }, "dsh-sherpa-stdout").apply {
                isDaemon = true
                start()
            }
            val stderrThread = Thread({
                runCatching {
                    proc.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        stderrBuf.append(reader.readText())
                    }
                }
            }, "dsh-sherpa-stderr").apply {
                isDaemon = true
                start()
            }
            val finished = proc.waitFor(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                runCatching { proc.descendants().forEach { it.destroyForcibly() } }
                runCatching { proc.destroyForcibly() }
                take.activeProcess.compareAndSet(proc, null)
                if (!take.cancelled.get()) {
                    DesktopRuntime.logEvent("desktop speech: sherpa-onnx timed out after ${PROCESS_TIMEOUT_SECONDS}s")
                    EventQueue.invokeLater {
                        if (!take.cancelled.get()) listener.onProblem(DictationProblem.Timeout)
                    }
                }
                return
            }
            val code = proc.exitValue()
            runCatching { stdoutThread.join(2_000L) }
            runCatching { stderrThread.join(2_000L) }
            val stdout = stdoutBuf.toString().trim()
            val stderr = stderrBuf.toString().trim()
            take.activeProcess.compareAndSet(proc, null)
            if (take.cancelled.get()) return

            if (code == 0) {
                val jsonText = extractJsonText(stdout) ?: extractJsonText(stderr)
                val text = cleanRecognizedText(
                    jsonText ?: fallbackPlainText(stdout, wavFile.absolutePath),
                )
                if (text.isNotBlank()) {
                    DesktopRuntime.logEvent("desktop speech: recognized (${text.length} chars)")
                    EventQueue.invokeLater {
                        if (!take.cancelled.get()) listener.onResults(listOf(text))
                    }
                } else {
                    DesktopRuntime.logEvent("desktop speech: empty recognition result; stdout=${stdout.take(400)} | stderr=${stderr.take(400)}")
                    EventQueue.invokeLater {
                        if (!take.cancelled.get()) listener.onProblem(DictationProblem.NoMatch)
                    }
                }
            } else {
                DesktopRuntime.logEvent("desktop speech recognition failed (exit $code): stdout=${stdout.take(400)} | stderr=${stderr.take(400)}")
                EventQueue.invokeLater {
                    if (!take.cancelled.get()) listener.onProblem(DictationProblem.Failed)
                }
            }
        } catch (e: Exception) {
            if (!take.cancelled.get()) {
                DesktopRuntime.logEvent("desktop speech error: ${e.javaClass.simpleName}: ${e.message}")
                EventQueue.invokeLater {
                    if (!take.cancelled.get()) listener.onProblem(DictationProblem.Failed)
                }
            }
        } finally {
            // Wait briefly for a killed subprocess to release its Windows file handle before deleting.
            runCatching { startedProc?.waitFor(500L, TimeUnit.MILLISECONDS) }
            deleteWavReliably(wavFile)
        }
    }

    private fun deleteWavReliably(wavFile: File) {
        repeat(5) { attempt ->
            if (!wavFile.exists()) return
            if (runCatching { wavFile.delete() }.getOrDefault(false)) return
            if (attempt < 4) runCatching { Thread.sleep(50L) }
        }
    }

    private fun sweepStaleWavFiles() {
        val cutoffMs = System.currentTimeMillis() - STALE_WAV_AGE_MS
        val dirs = buildList {
            add(DesktopRuntime.cacheDir)
            if (Platform.isWindows()) {
                System.getProperty("java.io.tmpdir")?.takeIf { it.isNotBlank() }?.let(::File)?.let(::add)
                add(File("C:\\Windows\\Temp"))
            }
        }.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val files = runCatching {
                dir.listFiles { f ->
                    f.isFile &&
                        f.name.endsWith(".wav") &&
                        (f.name.startsWith("dsh-dictation-") || f.name.startsWith("dictation-"))
                }
            }.getOrNull() ?: continue
            for (f in files) {
                if (f.lastModified() < cutoffMs) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    private fun selectTempWavFile(): File {
        val fileName = "dsh-dictation-${System.currentTimeMillis()}.wav"
        if (!Platform.isWindows()) {
            return File(DesktopRuntime.cacheDir, fileName)
        }
        val candidates = buildList {
            add(DesktopRuntime.cacheDir)
            System.getProperty("java.io.tmpdir")?.takeIf { it.isNotBlank() }?.let(::File)?.let(::add)
            add(File("C:\\Windows\\Temp"))
        }
        for (dir in candidates) {
            val path = dir.absolutePath
            if (path.all { it.code < 128 } && (dir.isDirectory || dir.mkdirs()) && dir.canWrite()) {
                return File(dir, fileName)
            }
        }
        return File(DesktopRuntime.cacheDir, fileName)
    }

    private fun resolveInstallDir(): File? {
        val loc = runCatching {
            DesktopSherpaSpeechEngine::class.java.protectionDomain?.codeSource?.location
        }.getOrNull() ?: return null
        val jarFile = runCatching { File(loc.toURI()) }.getOrNull()
            ?: runCatching { File(java.net.URLDecoder.decode(loc.path, "UTF-8")) }.getOrNull()
            ?: return null
        return jarFile.parentFile?.parentFile
    }

    private fun findSherpaBinary(): String? {
        val isWin = Platform.isWindows()
        val ext = if (isWin) ".exe" else ""
        val javaHome = System.getProperty("java.home")?.takeIf { it.isNotBlank() }?.let(::File)
        val installDir = resolveInstallDir()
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

    private fun findSherpaModelDir(): File? {
        val javaHome = System.getProperty("java.home")?.takeIf { it.isNotBlank() }?.let(::File)
        val installDir = resolveInstallDir()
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

    private fun buildSherpaCommand(bin: String, modelDir: File?, wavFile: File, language: String?): List<String> {
        val args = mutableListOf(bin)
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        args += "--num-threads=$threads"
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
                            "--sense-voice-language=${mapSenseVoiceLanguage(language)}",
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

    private fun mapSenseVoiceLanguage(language: String?): String {
        val raw = language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (raw != null) {
            if (raw == "yue" || raw == "zh-hk" || raw == "zh_hk" || raw == "zh-yue" || raw == "zh_yue") {
                return "yue"
            }
            val code = raw.split('-', '_').firstOrNull()
            return when (code) {
                "zh", "en", "ja", "ko", "yue" -> code
                else -> "auto"
            }
        }
        // When dictation language is left on default ("Follow app / device"), pin to CJK if the
        // active app UI or OS locale is zh/ja/ko: SenseVoiceSmall's `auto` LID frequently
        // misclassifies short Chinese utterances as English. Keep `auto` on English/other locales
        // so multilingual users are not locked out of Chinese.
        val activeTag = com.labteto.dshmobile.desktop.res.DshRes.activeLocale.lowercase()
        val sysLang = java.util.Locale.getDefault().language.lowercase()
        return when {
            activeTag.startsWith("zh") || sysLang == "zh" -> "zh"
            activeTag.startsWith("ja") || sysLang == "ja" -> "ja"
            activeTag.startsWith("ko") || sysLang == "ko" -> "ko"
            else -> "auto"
        }
    }

    /** Extracts `"text"` from a structured sherpa-onnx JSON line; returns null if no JSON result is present. */
    private fun extractJsonText(output: String): String? {
        if (output.isBlank()) return null
        for (rawLine in output.lines()) {
            val line = rawLine.trim()
            val openBrace = line.indexOf('{')
            val closeBrace = line.lastIndexOf('}')
            if (openBrace >= 0 && closeBrace > openBrace) {
                val candidate = line.substring(openBrace, closeBrace + 1)
                val parsed = runCatching {
                    val obj = Json.parseToJsonElement(candidate).jsonObject
                    if ("text" in obj) obj["text"]?.jsonPrimitive?.contentOrNull ?: "" else null
                }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        return null
    }

    private fun fallbackPlainText(stdout: String, wavPath: String): String {
        if (stdout.isBlank()) return ""
        val lines = stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val filtered = lines.filterNot { line ->
            line == wavPath ||
                line == "----" ||
                line.startsWith("[") ||
                line.startsWith("{") ||
                line.startsWith("Done!", ignoreCase = true) ||
                line.startsWith("Started", ignoreCase = true) ||
                line.startsWith("Creating recognizer", ignoreCase = true) ||
                line.startsWith("num threads:", ignoreCase = true) ||
                line.startsWith("decoding method:", ignoreCase = true) ||
                line.startsWith("Elapsed seconds:", ignoreCase = true) ||
                line.startsWith("Real time factor", ignoreCase = true) ||
                line.contains(".cc:") ||
                line.contains(".h:")
        }
        return filtered.lastOrNull().orEmpty()
    }

    private fun cleanRecognizedText(raw: String): String {
        val stripped = raw.replace(Regex("<\\|[^|]+\\|>"), "").trim()
        // Clean out known silence hallucinations (single punctuation mark, filler tokens)
        if (stripped in listOf(".", "。", ",", "，", "?", "？", "!", "！", "그.", "그", "어.", "어", "...")) {
            return ""
        }
        if (stripped.all { it in ".,?!~`@#$%^&*()_+-=[]{}|;:'\"<>/\\ \t\r\n\u3002\uFF0C\uFF1F\uFF01\u3001" }) {
            return ""
        }
        return stripped
    }

    private fun openMicrophoneLine(): Pair<TargetDataLine, AudioFormat>? {
        // Prefer hardware-native 48/44.1 kHz capture over driver-level 16 kHz resampling (ALSA plug /
        // DirectSound often use crude linear decimation and blindly mix out-of-phase laptop mic arrays).
        val candidates = listOf(
            AudioFormat(48000.0f, 16, 2, true, false),
            AudioFormat(48000.0f, 16, 1, true, false),
            AudioFormat(44100.0f, 16, 2, true, false),
            AudioFormat(44100.0f, 16, 1, true, false),
            AudioFormat(16000.0f, 16, 1, true, false),
        )
        fun tryMixer(mixer: javax.sound.sampled.Mixer, label: String): Pair<TargetDataLine, AudioFormat>? {
            for (fmt in candidates) {
                val info = DataLine.Info(TargetDataLine::class.java, fmt)
                if (!mixer.isLineSupported(info)) continue
                val line = runCatching {
                    (mixer.getLine(info) as? TargetDataLine)?.apply {
                        open(fmt)
                        start()
                    }
                }.getOrNull()
                if (line != null) {
                    DesktopRuntime.logEvent("desktop speech: opened $label '${mixer.mixerInfo.name}' fmt=$fmt")
                    return line to fmt
                }
            }
            return null
        }

        // 1. Try the JVM's OS-default mixer across all sample rates (locale-independent on Windows & Linux).
        runCatching { AudioSystem.getMixer(null) }.getOrNull()?.let { defaultMixer ->
            tryMixer(defaultMixer, "system-default mixer")?.let { return it }
        }

        // 2. Try explicitly recognized default/audio-server capture mixers (PipeWire, PulseAudio, ALSA default, Windows primary).
        val allMixers = AudioSystem.getMixerInfo()
        val preferredMixers = allMixers.filter { info ->
            val name = info.name.lowercase()
            val desc = info.description.lowercase()
            name == "default [default]" ||
                name.startsWith("default ") ||
                name.contains("pulse") || desc.contains("pulse") ||
                name.contains("pipewire") || desc.contains("pipewire") ||
                name.contains("primary sound capture") || desc.contains("primary sound capture") ||
                name.contains("主声音捕获") || desc.contains("主声音捕获")
        }
        for (mixerInfo in preferredMixers) {
            val mixer = runCatching { AudioSystem.getMixer(mixerInfo) }.getOrNull() ?: continue
            tryMixer(mixer, "preferred mixer")?.let { return it }
        }

        // 3. Try AudioSystem.getTargetDataLine(fmt) directly.
        for (fmt in candidates) {
            val line = runCatching {
                AudioSystem.getTargetDataLine(fmt).apply {
                    open(fmt)
                    start()
                }
            }.getOrNull()
            if (line != null) {
                DesktopRuntime.logEvent("desktop speech: opened AudioSystem default line fmt=$fmt")
                return line to fmt
            }
        }

        // 4. Fall back to remaining capture mixers.
        for (mixerInfo in allMixers) {
            if (mixerInfo in preferredMixers) continue
            val mixer = runCatching { AudioSystem.getMixer(mixerInfo) }.getOrNull() ?: continue
            tryMixer(mixer, "fallback mixer")?.let { return it }
        }
        DesktopRuntime.logEvent("desktop speech: no usable capture mixer among [${allMixers.joinToString { it.name }}]")
        return null
    }

    private data class PreprocessedAudio(
        val pcmBytes: ByteArray,
        val peak: Int,
        val activeSamples: Int,
        val speechRms: Double,
        val noiseRms: Double,
        val gain: Double,
        val channelMode: String,
    )

    private fun isEffectiveSpeech(pcmData: ByteArray, maxPeak: Int, activeSamples: Int): Boolean {
        // Minimum duration: at least 0.2 seconds (3200 samples * 2 bytes = 6400 bytes)
        if (pcmData.size < 6400) return false
        return maxPeak >= 80 && activeSamples >= 60
    }

    /**
     * Full desktop speech DSP front-end:
     * 1. Stereo channel selection / phase-aware merge (prevents laptop dual-mic phase cancellation).
     * 2. Blackman-windowed sinc anti-aliasing decimation to 16 kHz (>60 dB stopband attenuation).
     * 3. 2nd-order Butterworth 85 Hz high-pass filter (removes DC offset, 50/60 Hz mains hum, fan rumble).
     * 4. Mic-open fade-in + leading/trailing silence trimming (with generous speech margins).
     * 5. Noise-aware speech-RMS normalization + smooth tanh soft-knee limiter.
     */
    private fun preprocessTo16kMono(rawBytes: ByteArray, srcFormat: AudioFormat): PreprocessedAudio {
        val channels = srcFormat.channels.coerceAtLeast(1)
        val srcRate = srcFormat.sampleRate.toInt().coerceAtLeast(8000)
        val frameSize = 2 * channels
        val frameCount = rawBytes.size / frameSize
        if (frameCount <= 0) {
            return PreprocessedAudio(ByteArray(0), 0, 0, 0.0, 0.0, 1.0, "empty")
        }

        // 1. Extract float mono signal with phase-aware stereo handling.
        val (monoSrc, channelMode) = extractCleanMono(rawBytes, frameCount, channels, srcRate)

        // 2. Resample to 16 kHz with windowed-sinc anti-aliasing FIR filter.
        val mono16k = if (srcRate == 16000) monoSrc else resampleSincTo16k(monoSrc, srcRate)

        // 3. Remove residual DC offset and low-frequency rumble/hum (<85 Hz).
        applyHighPass85Hz(mono16k, 16000.0)

        // 4. Gentle 25 ms fade-in to suppress mic-open transient pop.
        val fadeSamples = minOf(400, mono16k.size)
        for (i in 0 until fadeSamples) {
            mono16k[i] *= (i.toDouble() / fadeSamples.toDouble())
        }

        // 5. Estimate noise floor and speech RMS across 20 ms frames, then trim long outer silence.
        val frameLen = 320 // 20 ms at 16 kHz
        val numFrames = mono16k.size / frameLen
        val frameRms = DoubleArray(numFrames)
        for (f in 0 until numFrames) {
            var sumSq = 0.0
            val base = f * frameLen
            for (k in 0 until frameLen) {
                val v = mono16k[base + k]
                sumSq += v * v
            }
            frameRms[f] = Math.sqrt(sumSq / frameLen)
        }

        val sortedRms = frameRms.sortedArray()
        val noiseRms = if (sortedRms.isNotEmpty()) sortedRms[(sortedRms.size * 15 / 100).coerceIn(0, sortedRms.lastIndex)] else 0.0
        val speechRms = if (sortedRms.isNotEmpty()) sortedRms[(sortedRms.size * 85 / 100).coerceIn(0, sortedRms.lastIndex)] else 0.0

        val trimmed = trimOuterSilence(mono16k, frameRms, frameLen, noiseRms, speechRms)

        // Measure pre-gain speech presence so pure silence isn't amplified into false speech.
        var rawPeak = 0
        var activeSamples = 0
        for (v in trimmed) {
            val abs = Math.abs(v).toInt()
            if (abs > rawPeak) rawPeak = abs
            if (abs > 60) activeSamples++
        }

        // 6. Noise-aware speech-RMS normalization with soft-knee limiter.
        val targetSpeechRms = 4200.0 // ~-18 dBFS, ideal operating range for SenseVoiceSmall
        val maxGainForNoise = if (noiseRms > 1.0) (650.0 / noiseRms).coerceAtLeast(1.0) else 6.0
        val desiredGain = if (speechRms > 40.0) (targetSpeechRms / speechRms) else 1.0
        val gain = desiredGain.coerceIn(1.0, minOf(6.0, maxGainForNoise))

        val out = ByteArray(trimmed.size * 2)
        val knee = 24000.0
        val headroom = 32767.0 - knee
        for (i in trimmed.indices) {
            var v = trimmed[i] * gain
            val absV = Math.abs(v)
            if (absV > knee) {
                val excess = (absV - knee) / headroom
                val limited = knee + headroom * Math.tanh(excess)
                v = if (v >= 0.0) limited else -limited
            }
            val s = v.toInt().coerceIn(-32768, 32767)
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }

        return PreprocessedAudio(
            pcmBytes = out,
            peak = rawPeak,
            activeSamples = activeSamples,
            speechRms = speechRms,
            noiseRms = noiseRms,
            gain = gain,
            channelMode = channelMode,
        )
    }

    private fun extractCleanMono(
        rawBytes: ByteArray,
        frameCount: Int,
        channels: Int,
        srcRate: Int,
    ): Pair<DoubleArray, String> {
        val frameSize = 2 * channels
        val ch0 = DoubleArray(frameCount)
        var mean0 = 0.0
        for (i in 0 until frameCount) {
            val idx0 = i * frameSize
            val s0 = ((rawBytes[idx0].toInt() and 0xFF) or (rawBytes[idx0 + 1].toInt() shl 8)).toShort().toDouble()
            ch0[i] = s0
            mean0 += s0
        }
        mean0 /= frameCount
        for (i in 0 until frameCount) ch0[i] -= mean0
        if (channels <= 1) return ch0 to "mono"

        val ch1 = DoubleArray(frameCount)
        var mean1 = 0.0
        for (i in 0 until frameCount) {
            val idx1 = i * frameSize + 2
            val s1 = ((rawBytes[idx1].toInt() and 0xFF) or (rawBytes[idx1 + 1].toInt() shl 8)).toShort().toDouble()
            ch1[i] = s1
            mean1 += s1
        }
        mean1 /= frameCount
        for (i in 0 until frameCount) ch1[i] -= mean1

        // High-pass copy for unbiased channel comparison (ignores DC/hum).
        val f0 = ch0.copyOf().also { applyHighPass85Hz(it, srcRate.toDouble()) }
        val f1 = ch1.copyOf().also { applyHighPass85Hz(it, srcRate.toDouble()) }
        var e0 = 0.0
        var e1 = 0.0
        var dot = 0.0
        for (i in 0 until frameCount) {
            e0 += f0[i] * f0[i]
            e1 += f1[i] * f1[i]
            dot += f0[i] * f1[i]
        }
        val rms0 = Math.sqrt(e0 / frameCount)
        val rms1 = Math.sqrt(e1 / frameCount)
        val corr = if (e0 > 1e-6 && e1 > 1e-6) dot / Math.sqrt(e0 * e1) else 0.0

        // Merge in-phase balanced stereo (+3 dB uncorrelated noise reduction); otherwise pick stronger channel.
        val ratio = if (rms0 > 1e-6 && rms1 > 1e-6) rms0 / rms1 else 0.0
        return if (corr > 0.25 && ratio in 0.35..2.85) {
            val merged = DoubleArray(frameCount) { i -> 0.5 * (ch0[i] + ch1[i]) }
            merged to "stereo-merge"
        } else if (rms1 > rms0) {
            ch1 to "stereo-ch1"
        } else {
            ch0 to "stereo-ch0"
        }
    }

    private fun resampleSincTo16k(src: DoubleArray, srcRate: Int): DoubleArray {
        val dstCount = ((src.size.toLong() * 16000L) / srcRate).toInt().coerceAtLeast(1)
        val out = DoubleArray(dstCount)
        val ratio = srcRate.toDouble() / 16000.0
        if (ratio <= 1.0) {
            for (i in 0 until dstCount) {
                val pos = i * ratio
                val idx0 = pos.toInt().coerceIn(0, src.lastIndex)
                val idx1 = (idx0 + 1).coerceIn(0, src.lastIndex)
                val frac = pos - idx0
                out[i] = src[idx0] * (1.0 - frac) + src[idx1] * frac
            }
            return out
        }
        // Blackman-windowed sinc low-pass decimation (fc = 7200 Hz < 8000 Hz Nyquist, 33 taps).
        val cutoff = 7200.0 / srcRate.toDouble()
        val halfWidth = 16
        val twoPi = 2.0 * Math.PI
        for (i in 0 until dstCount) {
            val center = i * ratio
            val centerIdx = center.toInt()
            val start = (centerIdx - halfWidth).coerceAtLeast(0)
            val end = (centerIdx + halfWidth).coerceAtMost(src.lastIndex)
            var acc = 0.0
            var weightSum = 0.0
            for (j in start..end) {
                val dx = j - center
                val sinc = if (Math.abs(dx) < 1e-9) {
                    2.0 * cutoff
                } else {
                    Math.sin(twoPi * cutoff * dx) / (Math.PI * dx)
                }
                val u = (dx + halfWidth) / (2.0 * halfWidth)
                val window = if (u in 0.0..1.0) {
                    0.42 - 0.5 * Math.cos(twoPi * u) + 0.08 * Math.cos(2.0 * twoPi * u)
                } else {
                    0.0
                }
                val w = sinc * window
                acc += src[j] * w
                weightSum += w
            }
            out[i] = if (weightSum > 1e-9) acc / weightSum else 0.0
        }
        return out
    }

    /** 2nd-order Butterworth high-pass biquad at 85 Hz (strips DC offset, 50/60 Hz hum, fan rumble). */
    private fun applyHighPass85Hz(samples: DoubleArray, sampleRate: Double) {
        if (samples.size < 4) return
        val w0 = 2.0 * Math.PI * 85.0 / sampleRate
        val cosW0 = Math.cos(w0)
        val alpha = Math.sin(w0) / (2.0 * 0.7071067811865476)
        val a0 = 1.0 + alpha
        val b0 = ((1.0 + cosW0) * 0.5) / a0
        val b1 = (-(1.0 + cosW0)) / a0
        val b2 = ((1.0 + cosW0) * 0.5) / a0
        val a1 = (-2.0 * cosW0) / a0
        val a2 = (1.0 - alpha) / a0

        var x1 = samples[0]
        var x2 = samples[0]
        var y1 = 0.0
        var y2 = 0.0
        for (i in samples.indices) {
            val x0 = samples[i]
            val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            samples[i] = y0
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }
    }

    private fun trimOuterSilence(
        samples: DoubleArray,
        frameRms: DoubleArray,
        frameLen: Int,
        noiseRms: Double,
        speechRms: Double,
    ): DoubleArray {
        if (frameRms.size < 20 || speechRms < 60.0) return samples
        val threshold = maxOf(noiseRms * 2.2, speechRms * 0.12, 55.0)
        var firstActive = -1
        var lastActive = -1
        for (i in frameRms.indices) {
            if (frameRms[i] >= threshold) {
                if (firstActive < 0) firstActive = i
                lastActive = i
            }
        }
        if (firstActive < 0 || lastActive < firstActive) return samples
        // Keep generous 260 ms lead-in (13 frames) and 300 ms tail (15 frames) for SenseVoice context.
        val startFrame = (firstActive - 13).coerceAtLeast(0)
        val endFrame = (lastActive + 16).coerceAtMost(frameRms.size)
        val startSample = (startFrame * frameLen).coerceIn(0, samples.size)
        val endSample = (endFrame * frameLen).coerceIn(startSample, samples.size)
        if (endSample - startSample < 3200) return samples
        return samples.copyOfRange(startSample, endSample)
    }

    private interface WinUser : StdCallLibrary {
        fun keybd_event(bVk: Byte, bScan: Byte, dwFlags: Int, dwExtraInfo: Pointer?)
    }

    private val winUser: WinUser? by lazy {
        if (Platform.isWindows()) {
            runCatching { Native.load("user32", WinUser::class.java) }.getOrNull()
        } else null
    }

    private fun triggerWindowsVoiceTyping() {
        runCatching {
            val user = winUser ?: return@runCatching
            val VK_LWIN: Byte = 0x5B
            val VK_H: Byte = 0x48
            val KEYEVENTF_KEYUP = 2
            user.keybd_event(VK_LWIN, 0.toByte(), 0, null)
            user.keybd_event(VK_H, 0.toByte(), 0, null)
            user.keybd_event(VK_H, 0.toByte(), KEYEVENTF_KEYUP, null)
            user.keybd_event(VK_LWIN, 0.toByte(), KEYEVENTF_KEYUP, null)
        }
    }

    private fun writeWavFile(file: File, pcmData: ByteArray, format: AudioFormat) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            val totalAudioLen = pcmData.size.toLong()
            val totalDataLen = totalAudioLen + 36
            val longSampleRate = format.sampleRate.toLong()
            val channels = format.channels
            val byteRate = (format.sampleRate * channels * format.sampleSizeInBits / 8).toLong()

            val header = ByteArray(44)
            header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
            header[4] = (totalDataLen and 0xffL).toByte(); header[5] = (totalDataLen shr 8 and 0xffL).toByte()
            header[6] = (totalDataLen shr 16 and 0xffL).toByte(); header[7] = (totalDataLen shr 24 and 0xffL).toByte()
            header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
            header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
            header[16] = 16; header[17] = 0; header[18] = 0; header[19] = 0 // PCM chunk size
            header[20] = 1; header[21] = 0 // PCM format
            header[22] = channels.toByte(); header[23] = 0
            header[24] = (longSampleRate and 0xffL).toByte(); header[25] = (longSampleRate shr 8 and 0xffL).toByte()
            header[26] = (longSampleRate shr 16 and 0xffL).toByte(); header[27] = (longSampleRate shr 24 and 0xffL).toByte()
            header[28] = (byteRate and 0xffL).toByte(); header[29] = (byteRate shr 8 and 0xffL).toByte()
            header[30] = (byteRate shr 16 and 0xffL).toByte(); header[31] = (byteRate shr 24 and 0xffL).toByte()
            header[32] = (channels * 2).toByte(); header[33] = 0 // block align
            header[34] = 16; header[35] = 0 // bits per sample
            header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
            header[40] = (totalAudioLen and 0xffL).toByte(); header[41] = (totalAudioLen shr 8 and 0xffL).toByte()
            header[42] = (totalAudioLen shr 16 and 0xffL).toByte(); header[43] = (totalAudioLen shr 24 and 0xffL).toByte()
            out.write(header, 0, 44)
            out.write(pcmData)
        }
    }

    private companion object {
        const val MAX_RECORDING_SECONDS = 60L
        const val PROCESS_TIMEOUT_SECONDS = 45L
        const val STALE_WAV_AGE_MS = 5L * 60L * 1000L
    }
}

typealias LinuxSherpaSpeechEngine = DesktopSherpaSpeechEngine
typealias WindowsSpeechEngine = DesktopSherpaSpeechEngine
