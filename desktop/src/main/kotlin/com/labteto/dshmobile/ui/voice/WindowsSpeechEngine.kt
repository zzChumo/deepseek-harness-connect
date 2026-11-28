package com.labteto.dshmobile.ui.voice

import android.content.Context
import com.labteto.dshmobile.desktop.DesktopRuntime
import java.awt.EventQueue
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Windows native speech recognition using System.Speech.Recognition (SAPI).
 * Pre-installed on Windows 10 & 11; requires zero downloaded models or external services.
 */
class WindowsSpeechEngine(
    @Suppress("UNUSED_PARAMETER") private val context: Context,
) : SpeechEngine {

    override val available: Boolean = true

    private val processRef = AtomicReference<Process?>()
    private val activeListener = AtomicReference<SpeechListener?>()
    private val stopped = AtomicBoolean(false)

    override fun start(language: String?, listener: SpeechListener) {
        cancel()
        stopped.set(false)
        activeListener.set(listener)

        val cultureArg = language?.takeIf { it.isNotBlank() } ?: ""
        val script = """
            ${'$'}ErrorActionPreference = 'SilentlyContinue'
            Add-Type -AssemblyName System.Speech
            ${'$'}culture = '$cultureArg'
            ${'$'}engine = ${'$'}null
            if (${'$'}culture) {
                ${'$'}found = [System.Speech.Recognition.SpeechRecognitionEngine]::InstalledRecognizers() | Where-Object { ${'$'}_.CurrentCulture.Name -like "*${'$'}culture*" } | Select-Object -First 1
                if (${'$'}found) {
                    ${'$'}engine = New-Object System.Speech.Recognition.SpeechRecognitionEngine(${'$'}found.Id)
                }
            }
            if (-not ${'$'}engine) {
                ${'$'}engine = New-Object System.Speech.Recognition.SpeechRecognitionEngine
            }
            ${'$'}engine.SetInputToDefaultAudioDevice()
            ${'$'}grammar = New-Object System.Speech.Recognition.DictationGrammar
            ${'$'}engine.LoadGrammar(${'$'}grammar)

            Register-ObjectEvent -InputObject ${'$'}engine -EventName 'SpeechHypothesized' -Action {
                [Console]::WriteLine("PARTIAL:" + ${'$'}Event.SourceEventArgs.Result.Text)
            }
            Register-ObjectEvent -InputObject ${'$'}engine -EventName 'SpeechRecognized' -Action {
                [Console]::WriteLine("RESULT:" + ${'$'}Event.SourceEventArgs.Result.Text)
            }
            Register-ObjectEvent -InputObject ${'$'}engine -EventName 'AudioLevelUpdated' -Action {
                [Console]::WriteLine("LEVEL:" + ${'$'}Event.SourceEventArgs.AudioLevel)
            }
            [Console]::WriteLine("READY")
            ${'$'}engine.RecognizeAsync([System.Speech.Recognition.RecognizeMode]::Multiple)

            ${'$'}null = [Console]::ReadLine()
            ${'$'}engine.RecognizeAsyncStop()
        """.trimIndent()

        val pb = ProcessBuilder(
            "powershell",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy", "Bypass",
            "-Command", script,
        ).redirectErrorStream(true)

        val process = try {
            pb.start()
        } catch (e: Exception) {
            DesktopRuntime.logEvent("windows speech engine launch failed: ${e.message}")
            EventQueue.invokeLater { listener.onProblem(DictationProblem.Audio) }
            return
        }
        processRef.set(process)

        val reader = Thread({
            val resultsAccumulated = mutableListOf<String>()
            try {
                BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { br ->
                    var line: String? = br.readLine()
                    while (line != null && !stopped.get()) {
                        val text = line.trim()
                        when {
                            text == "READY" -> {
                                EventQueue.invokeLater {
                                    if (!stopped.get()) listener.onReady()
                                }
                            }
                            text.startsWith("LEVEL:") -> {
                                val levelInt = text.removePrefix("LEVEL:").toIntOrNull() ?: 0
                                val fraction = (levelInt / 100f).coerceIn(0f, 1f)
                                EventQueue.invokeLater {
                                    if (!stopped.get()) listener.onLevel(fraction)
                                }
                            }
                            text.startsWith("PARTIAL:") -> {
                                val partial = text.removePrefix("PARTIAL:").trim()
                                EventQueue.invokeLater {
                                    if (!stopped.get()) listener.onPartial(stable = null, unstable = partial)
                                }
                            }
                            text.startsWith("RESULT:") -> {
                                val result = text.removePrefix("RESULT:").trim()
                                if (result.isNotEmpty()) {
                                    resultsAccumulated.add(result)
                                    EventQueue.invokeLater {
                                        if (!stopped.get()) listener.onResults(listOf(result))
                                    }
                                }
                            }
                        }
                        line = br.readLine()
                    }
                }
            } catch (_: Exception) {
            } finally {
                if (!stopped.get() && resultsAccumulated.isEmpty()) {
                    EventQueue.invokeLater { listener.onEndOfSpeech() }
                }
            }
        }, "dsh-windows-speech-reader")
        reader.isDaemon = true
        reader.start()
    }

    override fun stopListening() {
        if (stopped.compareAndSet(false, true)) {
            val process = processRef.get()
            if (process != null) {
                runCatching {
                    process.outputStream.bufferedWriter().use {
                        it.write("STOP\n")
                        it.flush()
                    }
                }
                Thread {
                    val deadline = System.currentTimeMillis() + 1_500L
                    while (process.isAlive && System.currentTimeMillis() < deadline) {
                        Thread.sleep(50)
                    }
                    if (process.isAlive) {
                        runCatching { process.descendants().forEach { it.destroyForcibly() } }
                        runCatching { process.destroyForcibly() }
                    }
                }.also { it.isDaemon = true }.start()
            }
        }
    }

    override fun cancel() {
        stopped.set(true)
        val process = processRef.getAndSet(null) ?: return
        runCatching { process.descendants().forEach { it.destroyForcibly() } }
        runCatching { process.destroyForcibly() }
    }

    override fun release() {
        cancel()
        activeListener.set(null)
    }
}
