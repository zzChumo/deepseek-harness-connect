package com.labteto.dshmobile.ui.voice

import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary

/**
 * Fallback on Windows when bundled `sherpa-onnx` is absent: dispatches `Win+H` to open native
 * Windows Voice Typing.
 */
internal object WindowsVoiceTypingFallback {

    private interface WinUser : StdCallLibrary {
        fun keybd_event(bVk: Byte, bScan: Byte, dwFlags: Int, dwExtraInfo: Pointer?)
    }

    private val winUser: WinUser? by lazy {
        if (Platform.isWindows()) {
            runCatching { Native.load("user32", WinUser::class.java) }.getOrNull()
        } else {
            null
        }
    }

    fun trigger() {
        runCatching {
            val user = winUser ?: return@runCatching
            val vkLwin: Byte = 0x5B
            val vkH: Byte = 0x48
            val keyEventKeyUp = 2
            user.keybd_event(vkLwin, 0.toByte(), 0, null)
            user.keybd_event(vkH, 0.toByte(), 0, null)
            user.keybd_event(vkH, 0.toByte(), keyEventKeyUp, null)
            user.keybd_event(vkLwin, 0.toByte(), keyEventKeyUp, null)
        }
    }
}
