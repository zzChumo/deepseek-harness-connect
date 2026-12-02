package com.labteto.dshmobile.ui.voice

import android.content.Context
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import java.awt.EventQueue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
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

    private val stopped = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val recordingLine = AtomicReference<TargetDataLine?>()
    private val recordingThread = AtomicReference<Thread?>()
    private val activeProcess = AtomicReference<Process?>()

    override fun start(language: String?, listener: SpeechListener) {
        cancel()
        stopped.set(false)
        cancelled.set(false)

        val format = AudioFormat(16000.0f, 16, 1, true, false)
        val info = DataLine.Info(TargetDataLine::class.java, format)

        val line: TargetDataLine? = runCatching {
            (AudioSystem.getLine(info) as? TargetDataLine)?.apply {
                open(format)
                start()
            }
        }.getOrNull()

        if (line == null) {
            DesktopRuntime.logEvent("desktop speech engine: cannot open microphone target data line")
            EventQueue.invokeLater { listener.onProblem(DictationProblem.Audio) }
            return
        }
        recordingLine.set(line)

        // Immediately notify listener that engine is ready and listening — eliminates the 10s "preparing" freeze
        EventQueue.invokeLater { listener.onReady() }

        val pcmOut = ByteArrayOutputStream()
        val thread = Thread({
            val buffer = ByteArray(2048)
            try {
                while (!stopped.get() && line.isOpen) {
                    val read = line.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        pcmOut.write(buffer, 0, read)
                        val fraction = calculateRmsLevel(buffer, read)
                        EventQueue.invokeLater {
                            if (!stopped.get()) listener.onLevel(fraction)
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { line.stop() }
                runCatching { line.close() }
                if (!cancelled.get()) {
                    val pcmBytes = pcmOut.toByteArray()
                    if (pcmBytes.isNotEmpty()) {
                        processAudioWithSherpa(pcmBytes, format, language, listener)
                    } else {
                        EventQueue.invokeLater { listener.onProblem(DictationProblem.NoMatch) }
                    }
                }
            }
        }, "dsh-desktop-sherpa-recorder")

        recordingThread.set(thread)
        thread.isDaemon = true
        thread.start()
    }

    override fun stopListening() {
        if (stopped.compareAndSet(false, true)) {
            recordingLine.get()?.let { line ->
                runCatching { line.stop() }
                runCatching { line.close() }
            }
        }
    }

    override fun cancel() {
        stopped.set(true)
        cancelled.set(true)
        recordingLine.getAndSet(null)?.let { line ->
            runCatching { line.stop() }
            runCatching { line.close() }
        }
        recordingThread.getAndSet(null)?.interrupt()
        activeProcess.getAndSet(null)?.let { p ->
            runCatching { p.descendants().forEach { it.destroyForcibly() } }
            runCatching { p.destroyForcibly() }
        }
    }

    override fun release() {
        cancel()
    }

    private fun calculateRmsLevel(buffer: ByteArray, bytesRead: Int): Float {
        var sum = 0.0
        val samples = bytesRead / 2
        if (samples <= 0) return 0f
        for (i in 0 until bytesRead step 2) {
            val sample = (buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)
            val shortSample = sample.toShort().toDouble()
            sum += shortSample * shortSample
        }
        val rms = Math.sqrt(sum / samples)
        return (rms / 32768.0 * 3.5).coerceIn(0.0, 1.0).toFloat()
    }

    private fun processAudioWithSherpa(
        pcmData: ByteArray,
        format: AudioFormat,
        language: String?,
        listener: SpeechListener,
    ) {
        val wavFile = File(DesktopRuntime.cacheDir, "dictation-${System.currentTimeMillis()}.wav")
        try {
            writeWavFile(wavFile, pcmData, format)
            val sherpaBin = findSherpaBinary()
            if (sherpaBin == null) {
                if (Platform.isWindows()) {
                    DesktopRuntime.logEvent("desktop speech: sherpa-onnx not found on Windows; falling back to native Windows Voice Typing (Win+H)")
                    triggerWindowsVoiceTyping()
                    EventQueue.invokeLater { listener.onEndOfSpeech() }
                    return
                }
                DesktopRuntime.logEvent("desktop speech: sherpa-onnx binary not found; please install sherpa-onnx")
                EventQueue.invokeLater { listener.onProblem(DictationProblem.Service) }
                return
            }
            val modelDir = findSherpaModelDir()
            val cmd = buildSherpaCommand(sherpaBin, modelDir, wavFile, language)
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            File(sherpaBin).parentFile?.let { binDir ->
                if (!Platform.isWindows()) {
                    val prev = pb.environment()["LD_LIBRARY_PATH"].orEmpty()
                    pb.environment()["LD_LIBRARY_PATH"] = if (prev.isEmpty()) binDir.absolutePath else "${binDir.absolutePath}:$prev"
                }
            }
            val proc = pb.start()
            activeProcess.set(proc)

            val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
            val code = proc.waitFor()
            activeProcess.set(null)

            if (code == 0 && output.isNotEmpty()) {
                val lines = output.lines().filter { it.isNotBlank() }
                val text = lines.lastOrNull { !it.startsWith("[") } ?: output
                EventQueue.invokeLater { listener.onResults(listOf(text.trim())) }
            } else {
                DesktopRuntime.logEvent("desktop speech recognition failed (exit $code): $output")
                EventQueue.invokeLater { listener.onProblem(DictationProblem.NoMatch) }
            }
        } catch (e: Exception) {
            DesktopRuntime.logEvent("desktop speech error: ${e.message}")
            EventQueue.invokeLater { listener.onProblem(DictationProblem.Failed) }
        } finally {
            wavFile.delete()
        }
    }

    private fun findSherpaBinary(): String? {
        val isWin = Platform.isWindows()
        val ext = if (isWin) ".exe" else ""
        val installDir = runCatching {
            File(DesktopSherpaSpeechEngine::class.java.protectionDomain.codeSource.location.toURI()).parentFile?.parentFile
        }.getOrNull()
        val appDir = System.getenv("APPDIR")?.let(::File)
        val candidates = buildList {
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
            if (c.isFile && c.canExecute()) return c.absolutePath
        }
        for (cmd in listOf("sherpa-onnx-offline$ext", "sherpa-onnx$ext")) {
            if (runCatching { ProcessBuilder(cmd, "--help").start().waitFor() == 0 }.getOrDefault(false)) {
                return cmd
            }
        }
        return null
    }

    private fun findSherpaModelDir(): File? {
        val installDir = runCatching {
            File(DesktopSherpaSpeechEngine::class.java.protectionDomain.codeSource.location.toURI()).parentFile?.parentFile
        }.getOrNull()
        val appDir = System.getenv("APPDIR")?.let(::File)
        val rootDirs = buildList {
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
                    if (File(modelDir, "tokens.txt").readText(Charsets.UTF_8).contains("zh") ||
                        modelDir.name.contains("sense-voice", ignoreCase = true)
                    ) {
                        args += listOf(
                            "--tokens=${tokens.absolutePath}",
                            "--sense-voice=${effectiveModel.absolutePath}",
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
}

typealias LinuxSherpaSpeechEngine = DesktopSherpaSpeechEngine
typealias WindowsSpeechEngine = DesktopSherpaSpeechEngine
