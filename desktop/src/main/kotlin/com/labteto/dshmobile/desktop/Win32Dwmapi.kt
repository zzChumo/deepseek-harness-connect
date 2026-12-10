package com.labteto.dshmobile.desktop

import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.win32.StdCallLibrary

/**
 * Shared JNA binding for Windows Desktop Window Manager (`dwmapi.dll`), used by both
 * [WindowsWindowEffects] (rounded corners) and [WindowsNativeChrome] (frame extension).
 */
internal object Win32Dwmapi {

    interface Dwmapi : StdCallLibrary {
        fun DwmSetWindowAttribute(hwnd: HWND, attribute: Int, value: Pointer, size: Int): Int
        fun DwmExtendFrameIntoClientArea(hwnd: HWND, margins: Pointer): Int
    }

    val api: Dwmapi? by lazy {
        if (!Platform.isWindows()) null
        else runCatching { Native.load("dwmapi", Dwmapi::class.java) as Dwmapi }.getOrNull()
    }
}
