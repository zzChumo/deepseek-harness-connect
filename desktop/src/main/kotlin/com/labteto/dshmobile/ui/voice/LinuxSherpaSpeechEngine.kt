package com.labteto.dshmobile.ui.voice

import android.content.Context
import com.labteto.dshmobile.desktop.DesktopRuntime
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
 * Linux speech recognition engine powered by Sherpa-ONNX.
 *
 * Records audio using the standard Java Sound API (16 kHz, 16-bit mono PCM) while computing
 * real-time RMS volume levels for the UI. Invokes sherpa-onnx for offline or streaming
 * speech recognition.
 */
class LinuxSherpaSpeechEngine(
    @Suppress("UNUSED_PARAMETER") private val context: Context,
) : SpeechEngine {

    override val available: Boolean = true

    private val stopped = AtomicBoolean(false)
    private val recordingLine = AtomicReference<TargetDataLine?>()
    private val recordingThread = AtomicReference<Thread?>()
    private val activeProcess = AtomicReference<Process?>()

    override fun start(language: String?, listener: SpeechListener) {
        cancel()
        stopped.set(false)

        val format = AudioFormat(16000.0f, 16, 1, true, false)
        val info = DataLine.Info(TargetDataLine::class.java, format)

        val line: TargetDataLine? = runCatching {
            (AudioSystem.getLine(info) as? TargetDataLine)?.apply {
                open(format)
                start()
            }
        }.getOrNull()

        if (line == null) {
            DesktopRuntime.logEvent("linux sherpa speech engine: cannot open microphone target data line")
            EventQueue.invokeLater { listener.onProblem(DictationProblem.Audio) }
            return
        }
        recordingLine.set(line)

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
                if (!stopped.get()) {
                    val pcmBytes = pcmOut.toByteArray()
                    if (pcmBytes.isNotEmpty()) {
                        processAudioWithSherpa(pcmBytes, format, language, listener)
                    } else {
                        EventQueue.invokeLater { listener.onProblem(DictationProblem.NoMatch) }
                    }
                }
            }
        }, "dsh-linux-sherpa-recorder")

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
                DesktopRuntime.logEvent("linux sherpa speech: sherpa-onnx binary not found; please install sherpa-onnx")
                EventQueue.invokeLater { listener.onProblem(DictationProblem.Service) }
                return
            }
            val modelDir = findSherpaModelDir()
            val cmd = buildSherpaCommand(sherpaBin, modelDir, wavFile, language)
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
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
                DesktopRuntime.logEvent("linux sherpa speech failed (exit $code): $output")
                EventQueue.invokeLater { listener.onProblem(DictationProblem.NoMatch) }
            }
        } catch (e: Exception) {
            DesktopRuntime.logEvent("linux sherpa speech error: ${e.message}")
            EventQueue.invokeLater { listener.onProblem(DictationProblem.Failed) }
        } finally {
            wavFile.delete()
        }
    }

    private fun findSherpaBinary(): String? {
        val candidates = listOf(
            File(DesktopRuntime.appDataDir, "runtime/sherpa-onnx/sherpa-onnx-offline").absolutePath,
            File(DesktopRuntime.appDataDir, "runtime/sherpa-onnx/sherpa-onnx").absolutePath,
            "/usr/local/bin/sherpa-onnx-offline",
            "/usr/bin/sherpa-onnx-offline",
            "sherpa-onnx-offline",
            "sherpa-onnx",
        )
        for (c in candidates) {
            if (c.contains('/') && File(c).canExecute()) return c
            if (!c.contains('/') && runCatching { ProcessBuilder(c, "--version").start().waitFor() == 0 }.getOrDefault(false)) {
                return c
            }
        }
        return null
    }

    private fun findSherpaModelDir(): File? {
        val dirs = listOf(
            File(DesktopRuntime.appDataDir, "runtime/sherpa-onnx/models"),
            File(DesktopRuntime.appDataDir, "runtime/models"),
            File("/usr/share/sherpa-onnx/models"),
        )
        return dirs.firstOrNull { it.isDirectory }
    }

    private fun buildSherpaCommand(bin: String, modelDir: File?, wavFile: File, language: String?): List<String> {
        val args = mutableListOf(bin)
        if (modelDir != null) {
            val tokens = File(modelDir, "tokens.txt")
            val encoder = File(modelDir, "encoder.onnx")
            val decoder = File(modelDir, "decoder.onnx")
            val joiner = File(modelDir, "joiner.onnx")
            if (tokens.isFile && encoder.isFile) {
                args += listOf(
                    "--tokens=${tokens.absolutePath}",
                    "--encoder=${encoder.absolutePath}",
                    "--decoder=${decoder.absolutePath}",
                    "--joiner=${joiner.absolutePath}",
                )
            }
        }
        args += wavFile.absolutePath
        return args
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
