package com.labteto.dshmobile.ui.voice

import android.content.Context
import com.sun.jna.Platform

fun speechRecognitionAvailable(context: Context): Boolean =
    Platform.isWindows() || Platform.isLinux()

object DesktopSpeechEngineFactory {
    fun create(context: Context): SpeechEngine {
        return DesktopSherpaSpeechEngine(context)
    }
}

class DesktopDictationClock : DictationClock {
    override fun after(delayMs: Long, action: () -> Unit): () -> Unit {
        // Offline ONNX cold-start (loading 239 MB model + inference) can exceed 15s on slower CPUs/HDDs.
        val effectiveDelay = if (delayMs in 1L..5_000L) 45_000L else delayMs.coerceAtLeast(1L)
        val timer = javax.swing.Timer(effectiveDelay.toInt()) {
            action()
        }
        timer.isRepeats = false
        timer.start()
        return { timer.stop() }
    }
}
