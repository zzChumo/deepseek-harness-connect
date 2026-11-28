package com.labteto.dshmobile.ui.voice

import android.content.Context
import com.sun.jna.Platform

fun speechRecognitionAvailable(context: Context): Boolean =
    Platform.isWindows() || Platform.isLinux()

object DesktopSpeechEngineFactory {
    fun create(context: Context): SpeechEngine {
        return if (Platform.isWindows()) {
            WindowsSpeechEngine(context)
        } else {
            LinuxSherpaSpeechEngine(context)
        }
    }
}

class DesktopDictationClock : DictationClock {
    override fun after(delayMs: Long, action: () -> Unit): () -> Unit {
        val timer = javax.swing.Timer(delayMs.coerceAtLeast(1L).toInt()) {
            action()
        }
        timer.isRepeats = false
        timer.start()
        return { timer.stop() }
    }
}
