package com.labteto.dshmobile.ui.voice

import android.content.Context
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.runtime.ProcessUtils
import com.sun.jna.Platform
import java.awt.EventQueue
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

/**
 * Desktop speech recognition engine powered by offline `sherpa-onnx` with Windows Voice Typing
 * (`Win+H`) fallback when the local binary/model is absent.
 *
 * Audio DSP lives in [SpeechAudioPreprocessor], output parsing in [SherpaOutputParser], binary/model
 * lookup in [SherpaLocator], temp WAV I/O in [WavFileStore], and Win+H fallback in
 * [WindowsVoiceTypingFallback].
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
            recordingLine.getAndSet(null)?.closeQuietly(flush = true)
            recordingThread.getAndSet(null)?.interrupt()
            activeProcess.getAndSet(null)?.let { ProcessUtils.destroyTreeForcibly(it) }
        }

        fun postIfActive(onlyWhileRecording: Boolean = false, action: () -> Unit) {
            EventQueue.invokeLater {
                if (!cancelled.get() && (!onlyWhileRecording || !stopped.get())) action()
            }
        }
    }

    private val currentTake = AtomicReference<TakeSession?>()

    init {
        Thread({ WavFileStore.sweepStaleWavFiles() }, "dsh-sherpa-wav-sweep").apply {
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
            WavFileStore.sweepStaleWavFiles()

            // Resolve binary and model upfront so we never record audio only to discard it.
            val sherpaBin = SherpaLocator.findSherpaBinary()
            val modelDir = if (sherpaBin != null) SherpaLocator.findSherpaModelDir() else null
            DesktopRuntime.logEvent(
                "desktop speech: resolved bin=$sherpaBin modelDir=${modelDir?.absolutePath} " +
                    "os=${System.getProperty("os.name")} arch=${System.getProperty("os.arch")}",
            )
            if (take.cancelled.get()) return@Thread

            if (sherpaBin == null || modelDir == null) {
                if (Platform.isWindows()) {
                    DesktopRuntime.logEvent("desktop speech: sherpa-onnx unavailable on Windows (bin=$sherpaBin, model=$modelDir); triggering native Windows Voice Typing (Win+H)")
                    WindowsVoiceTypingFallback.trigger()
                    take.postIfActive { listener.onResults(emptyList()) }
                } else {
                    DesktopRuntime.logEvent("desktop speech: sherpa-onnx unavailable (bin=$sherpaBin, model=$modelDir)")
                    take.postIfActive { listener.onProblem(DictationProblem.Service) }
                }
                return@Thread
            }

            val opened = openMicrophoneLine()
            if (opened == null) {
                DesktopRuntime.logEvent("desktop speech engine: cannot open microphone target data line")
                take.postIfActive { listener.onProblem(DictationProblem.Audio) }
                return@Thread
            }
            val (line, captureFormat) = opened
            if (take.cancelled.get()) {
                line.closeQuietly()
                return@Thread
            }
            take.recordingLine.set(line)
            take.postIfActive { listener.onReady() }

            val rawBytes = captureRawAudio(take, line, captureFormat, listener)
            if (take.cancelled.get()) return@Thread

            val preprocessed = SpeechAudioPreprocessor.preprocessTo16kMono(rawBytes, captureFormat)
            val pcmBytes = preprocessed.pcmBytes
            DesktopRuntime.logEvent(
                "desktop speech: captured raw=${rawBytes.size}B pcm16k=${pcmBytes.size}B " +
                    "peak=${preprocessed.peak} speechRms=${"%.0f".format(preprocessed.speechRms)} " +
                    "noiseRms=${"%.0f".format(preprocessed.noiseRms)} gain=${"%.2f".format(preprocessed.gain)} " +
                    "ch=${preprocessed.channelMode} fmt=$captureFormat",
            )
            if (pcmBytes.isNotEmpty() &&
                SpeechAudioPreprocessor.isEffectiveSpeech(pcmBytes, preprocessed.peak, preprocessed.activeSamples)
            ) {
                processAudioWithSherpa(take, sherpaBin, modelDir, pcmBytes, targetFormat, language, listener)
            } else {
                DesktopRuntime.logEvent(
                    "desktop speech: audio was silent or below speech energy threshold " +
                        "(raw=${rawBytes.size}, peak=${preprocessed.peak}, active=${preprocessed.activeSamples})",
                )
                take.postIfActive { listener.onProblem(DictationProblem.NoMatch) }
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

    private fun captureRawAudio(
        take: TakeSession,
        line: TargetDataLine,
        captureFormat: AudioFormat,
        listener: SpeechListener,
    ): ByteArray {
        val pcmOut = ByteArrayOutputStream()
        val frameSize = captureFormat.frameSize.coerceAtLeast(2)
        val buffer = ByteArray((1024 / frameSize).coerceAtLeast(1) * frameSize)
        val maxRawBytes = (captureFormat.sampleRate.toLong() * frameSize * MAX_RECORDING_SECONDS)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        var lastLevelPostNs = 0L
        try {
            while (!take.stopped.get() && !take.cancelled.get() && line.isOpen) {
                val avail = line.available()
                if (avail < frameSize) {
                    Thread.sleep(10)
                    continue
                }
                val read = line.read(buffer, 0, minOf(buffer.size, (avail / frameSize) * frameSize))
                if (read <= 0) continue
                pcmOut.write(buffer, 0, read)
                val nowNs = System.nanoTime()
                if (nowNs - lastLevelPostNs >= LEVEL_UPDATE_INTERVAL_NS) {
                    lastLevelPostNs = nowNs
                    // DictationController normalizes rmsDb in [-2f, 10f] via (rmsDb + 2f) / 12f
                    val rmsDb = -2f + SpeechAudioPreprocessor.calculateRmsLevel(buffer, read) * 12f
                    take.postIfActive(onlyWhileRecording = true) { listener.onLevel(rmsDb) }
                }
                if (pcmOut.size() >= maxRawBytes) {
                    DesktopRuntime.logEvent("desktop speech: reached ${MAX_RECORDING_SECONDS}s capture cap; auto-stopping")
                    take.stopListening()
                    take.postIfActive { listener.onEndOfSpeech() }
                    break
                }
            }
            // Drain remaining buffered tail audio after stopListening() so final syllables aren't clipped.
            if (take.stopped.get() && !take.cancelled.get() && line.isOpen) {
                var drained = 0
                val maxDrain = 64 * 1024
                while (drained < maxDrain && !take.cancelled.get() && line.isOpen) {
                    val avail = line.available()
                    if (avail < frameSize) break
                    val toRead = minOf(buffer.size, (avail / frameSize) * frameSize, maxDrain - drained)
                    val read = if (toRead > 0) line.read(buffer, 0, toRead) else 0
                    if (read <= 0) break
                    pcmOut.write(buffer, 0, read)
                    drained += read
                }
            }
        } catch (_: Exception) {
        } finally {
            take.recordingLine.compareAndSet(line, null)
            line.closeQuietly()
        }
        return pcmOut.toByteArray()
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
        val wavFile = WavFileStore.selectTempWavFile()
        var startedProc: Process? = null
        try {
            if (take.cancelled.get()) return
            WavFileStore.writeWavFile(wavFile, pcmData, format)
            val cmd = SherpaLocator.buildSherpaCommand(sherpaBin, modelDir, wavFile, language)
            DesktopRuntime.logEvent("desktop speech: running ${cmd.joinToString(" ")}")
            val pb = ProcessBuilder(cmd)
            configureProcessEnvironment(pb, sherpaBin)
            val proc = pb.start()
            startedProc = proc
            take.activeProcess.set(proc)
            if (take.cancelled.get()) {
                ProcessUtils.destroyTreeForcibly(proc)
                return
            }

            val stdoutBuf = StringBuilder()
            val stderrBuf = StringBuilder()
            val stdoutThread = Thread({
                runCatching {
                    proc.inputStream.bufferedReader(Charsets.UTF_8).use { stdoutBuf.append(it.readText()) }
                }
            }, "dsh-sherpa-stdout").apply { isDaemon = true; start() }
            val stderrThread = Thread({
                runCatching {
                    proc.errorStream.bufferedReader(Charsets.UTF_8).use { stderrBuf.append(it.readText()) }
                }
            }, "dsh-sherpa-stderr").apply { isDaemon = true; start() }

            val finished = proc.waitFor(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                ProcessUtils.destroyTreeForcibly(proc)
                take.activeProcess.compareAndSet(proc, null)
                if (!take.cancelled.get()) {
                    DesktopRuntime.logEvent("desktop speech: sherpa-onnx timed out after ${PROCESS_TIMEOUT_SECONDS}s")
                    take.postIfActive { listener.onProblem(DictationProblem.Timeout) }
                }
                return
            }
            val code = proc.exitValue()
            runCatching { stdoutThread.join(2_000L) }
            runCatching { stderrThread.join(2_000L) }
            take.activeProcess.compareAndSet(proc, null)
            if (take.cancelled.get()) return
            dispatchRecognitionResult(take, code, stdoutBuf.toString().trim(), stderrBuf.toString().trim(), wavFile.absolutePath, listener)
        } catch (e: Exception) {
            if (!take.cancelled.get()) {
                DesktopRuntime.logEvent("desktop speech error: ${e.javaClass.simpleName}: ${e.message}")
                take.postIfActive { listener.onProblem(DictationProblem.Failed) }
            }
        } finally {
            // Wait briefly for a killed subprocess to release its Windows file handle before deleting.
            runCatching { startedProc?.waitFor(500L, TimeUnit.MILLISECONDS) }
            WavFileStore.deleteWavReliably(wavFile)
        }
    }

    private fun configureProcessEnvironment(pb: ProcessBuilder, sherpaBin: String) {
        val binDir = File(sherpaBin).parentFile ?: return
        pb.directory(binDir)
        val env = pb.environment()
        if (Platform.isWindows()) {
            val pathKey = env.keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "Path"
            val jreBin = System.getProperty("java.home")
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it, "bin") }
                ?.takeIf { it.isDirectory }
                ?.absolutePath
            env[pathKey] = listOfNotNull(binDir.absolutePath, jreBin, env[pathKey]?.takeIf { it.isNotEmpty() })
                .joinToString(File.pathSeparator)
        } else {
            val prev = env["LD_LIBRARY_PATH"].orEmpty()
            env["LD_LIBRARY_PATH"] = if (prev.isEmpty()) binDir.absolutePath else "${binDir.absolutePath}:$prev"
        }
    }

    private fun dispatchRecognitionResult(
        take: TakeSession,
        exitCode: Int,
        stdout: String,
        stderr: String,
        wavPath: String,
        listener: SpeechListener,
    ) {
        if (exitCode != 0) {
            DesktopRuntime.logEvent("desktop speech recognition failed (exit $exitCode): stdout=${stdout.take(400)} | stderr=${stderr.take(400)}")
            take.postIfActive { listener.onProblem(DictationProblem.Failed) }
            return
        }
        val jsonText = SherpaOutputParser.extractJsonText(stdout) ?: SherpaOutputParser.extractJsonText(stderr)
        val text = SherpaOutputParser.cleanRecognizedText(jsonText ?: SherpaOutputParser.fallbackPlainText(stdout, wavPath))
        if (text.isNotBlank()) {
            DesktopRuntime.logEvent("desktop speech: recognized (${text.length} chars)")
            take.postIfActive { listener.onResults(listOf(text)) }
        } else {
            DesktopRuntime.logEvent("desktop speech: empty recognition result; stdout=${stdout.take(400)} | stderr=${stderr.take(400)}")
            take.postIfActive { listener.onProblem(DictationProblem.NoMatch) }
        }
    }

    /**
     * Reads [PROBE_MILLIS] of audio from an already started [line] and returns the largest absolute
     * 16-bit sample seen. A digital-silence line yields 0 (or 1 LSB of electrical dither); a real
     * microphone, even idle, shows a noise floor of tens. Blocking reads are avoided: the loop polls
     * [TargetDataLine.available] and gives up at [PROBE_TIMEOUT_NS] so one dead device cannot stall
     * the whole start.
     */
    private fun probeSignalPeak(line: TargetDataLine, fmt: AudioFormat): Int {
        val frameSize = fmt.frameSize.coerceAtLeast(2)
        val buffer = ByteArray((1024 / frameSize).coerceAtLeast(1) * frameSize)
        val targetBytes = (fmt.sampleRate * frameSize * PROBE_MILLIS / 1000L).toInt()
            .coerceAtLeast(frameSize * 8)
        val deadlineNs = System.nanoTime() + PROBE_TIMEOUT_NS
        var peak = 0
        var captured = 0
        while (captured < targetBytes && System.nanoTime() < deadlineNs) {
            val avail = line.available()
            if (avail < frameSize) {
                Thread.sleep(5)
                continue
            }
            val toRead = minOf(buffer.size, (avail / frameSize) * frameSize, targetBytes - captured)
            if (toRead <= 0) break
            val read = line.read(buffer, 0, toRead)
            if (read <= 0) break
            captured += read
            val evenBytes = read and 1.inv()
            for (i in 0 until evenBytes step 2) {
                val sample = ((buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)).toShort()
                val abs = Math.abs(sample.toInt())
                if (abs > peak) peak = abs
            }
        }
        return peak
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
        // A capture line can open, start and stream without ever carrying audio: DirectSound's
        // "Primary Sound Capture Driver" on some Windows machines does exactly that at 48 kHz
        // stereo, handing back digital silence while the real microphone only answers in its
        // native format. Every candidate is therefore probed for a moment before it is accepted,
        // and a silent one is closed again so the next candidate gets its turn. A probe only runs
        // while the UI still says "starting" (onReady comes after this returns), so it costs no
        // words the person has spoken.
        val budgetNs = OPEN_BUDGET_NS
        val startNs = System.nanoTime()
        fun acceptIfLive(line: TargetDataLine, fmt: AudioFormat, source: String): Pair<TargetDataLine, AudioFormat>? {
            val probePeak = probeSignalPeak(line, fmt)
            if (probePeak < SILENT_PROBE_PEAK) {
                DesktopRuntime.logEvent(
                    "desktop speech: skipping $source fmt=$fmt (silent probe, peak=$probePeak)",
                )
                line.closeQuietly(flush = true)
                return null
            }
            DesktopRuntime.logEvent(
                "desktop speech: opened $source fmt=$fmt (probe peak=$probePeak)",
            )
            return line to fmt
        }

        fun tryMixer(mixer: javax.sound.sampled.Mixer, label: String): Pair<TargetDataLine, AudioFormat>? {
            for (fmt in candidates) {
                if (System.nanoTime() - startNs > budgetNs) return null
                val info = DataLine.Info(TargetDataLine::class.java, fmt)
                if (!mixer.isLineSupported(info)) continue
                val line = runCatching {
                    (mixer.getLine(info) as? TargetDataLine)?.apply {
                        open(fmt)
                        start()
                    }
                }.getOrNull() ?: continue
                acceptIfLive(line, fmt, "$label '${mixer.mixerInfo.name}'")?.let { return it }
            }
            return null
        }

        // 1. OS-default mixer across all sample rates (locale-independent on Windows & Linux).
        runCatching { AudioSystem.getMixer(null) }.getOrNull()?.let { defaultMixer ->
            tryMixer(defaultMixer, "system-default mixer")?.let { return it }
        }

        // 2. Recognized default/audio-server capture mixers (PipeWire, PulseAudio, ALSA default, Windows primary).
        val allMixers = AudioSystem.getMixerInfo()
        val preferredMixers = allMixers.filter(::isPreferredCaptureMixer)
        for (mixerInfo in preferredMixers) {
            if (System.nanoTime() - startNs > budgetNs) break
            val mixer = runCatching { AudioSystem.getMixer(mixerInfo) }.getOrNull() ?: continue
            tryMixer(mixer, "preferred mixer")?.let { return it }
        }

        // 3. AudioSystem.getTargetDataLine(fmt) directly.
        for (fmt in candidates) {
            if (System.nanoTime() - startNs > budgetNs) break
            val line = runCatching {
                AudioSystem.getTargetDataLine(fmt).apply {
                    open(fmt)
                    start()
                }
            }.getOrNull() ?: continue
            acceptIfLive(line, fmt, "AudioSystem default line")?.let { return it }
        }

        // 4. Remaining capture mixers.
        for (mixerInfo in allMixers) {
            if (System.nanoTime() - startNs > budgetNs) break
            if (mixerInfo in preferredMixers) continue
            val mixer = runCatching { AudioSystem.getMixer(mixerInfo) }.getOrNull() ?: continue
            tryMixer(mixer, "fallback mixer")?.let { return it }
        }
        DesktopRuntime.logEvent("desktop speech: no usable capture mixer among [${allMixers.joinToString { it.name }}]")
        return null
    }

    private fun isPreferredCaptureMixer(info: javax.sound.sampled.Mixer.Info): Boolean {
        val name = info.name.lowercase()
        val desc = info.description.lowercase()
        return name == "default [default]" ||
            name.startsWith("default ") ||
            listOf("pulse", "pipewire", "primary sound capture", "主声音捕获").any { it in name || it in desc }
    }

    private companion object {
        const val MAX_RECORDING_SECONDS = 60L
        const val PROCESS_TIMEOUT_SECONDS = 45L
        const val LEVEL_UPDATE_INTERVAL_NS = 33_000_000L // ~30 Hz waveform updates

        /** How much audio a candidate line must deliver before it is judged. */
        const val PROBE_MILLIS = 250L

        /** Hard cap on one probe, so an unresponsive device cannot hold up the start. */
        const val PROBE_TIMEOUT_NS = 400_000_000L

        /**
         * Peak below which a probing line is treated as digital silence. A real capture device
         * shows a noise floor of tens of LSBs even in a quiet room; a stalled DirectSound line
         * returns 0, or at most the 1 LSB of electrical dither.
         */
        const val SILENT_PROBE_PEAK = 3

        /** Whole-candidate-search budget: the controller gives up on start after 10 seconds. */
        const val OPEN_BUDGET_NS = 6_000_000_000L
    }
}

private fun TargetDataLine.closeQuietly(flush: Boolean = false) {
    runCatching { stop() }
    if (flush) runCatching { flush() }
    runCatching { close() }
}
