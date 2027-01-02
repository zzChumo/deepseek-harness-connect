package com.labteto.dshmobile.desktop

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.platform.win32.WinDef.HWND
import java.awt.Window
import java.util.WeakHashMap

/**
 * Windows 11 window-corner support.
 *
 * The port draws its own caption and the window is undecorated, so Windows leaves the frame square.
 * Windows 11 lets an app ask DWM for the system corner treatment through
 * `DWMWA_WINDOW_CORNER_PREFERENCE`; this applies it (and re-applies it when the window goes in or out
 * of this port's maximise, which fills the work area and should read as square, as a native maximised
 * window does).
 *
 * On Windows 10 and older the attribute does not exist: `DwmSetWindowAttribute` answers with a
 * failure HRESULT, nothing is changed, and the window keeps the square look it has always had.
 */
internal object WindowsWindowEffects {

    private const val DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1 = 19
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
    private const val DWMWA_WINDOW_CORNER_PREFERENCE = 33
    private const val DWMWCP_DONOTROUND = 1
    private const val DWMWCP_ROUND = 2

    /** Last value handed to DWM per window, so repeated compositions do not re-issue the call. */
    private val applied = WeakHashMap<Window, Boolean>()
    private val appliedDarkMode = WeakHashMap<Window, Boolean>()

    fun applyRoundedCorners(window: Window, rounded: Boolean) {
        if (!Platform.isWindows()) return
        if (applied[window] == rounded) return
        runCatching {
            val api = Win32Dwmapi.api ?: return
            val handle = Native.getWindowPointer(window) ?: return
            val preference = Memory(4)
            preference.setInt(0, if (rounded) DWMWCP_ROUND else DWMWCP_DONOTROUND)
            val hr = api.DwmSetWindowAttribute(HWND(handle), DWMWA_WINDOW_CORNER_PREFERENCE, preference, 4)
            applied[window] = rounded
            // hr == 0 on Windows 11 22000+; a failure means the OS does not know the attribute
            // (Windows 10 and older) and the window simply keeps its square corners.
            DesktopRuntime.logEvent("dwm corners: rounded=$rounded hr=$hr")
        }.onFailure {
            DesktopRuntime.logEvent("dwm corners: failed ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    fun applyDarkMode(window: Window, dark: Boolean) {
        if (!Platform.isWindows()) return
        if (appliedDarkMode[window] == dark) return
        runCatching {
            val api = Win32Dwmapi.api ?: return
            val handle = Native.getWindowPointer(window) ?: return
            val flag = Memory(4)
            flag.setInt(0, if (dark) 1 else 0)
            var hr = api.DwmSetWindowAttribute(HWND(handle), DWMWA_USE_IMMERSIVE_DARK_MODE, flag, 4)
            if (hr != 0) {
                hr = api.DwmSetWindowAttribute(HWND(handle), DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1, flag, 4)
            }
            appliedDarkMode[window] = dark
            DesktopRuntime.logEvent("dwm darkMode: dark=$dark hr=$hr")
        }.onFailure {
            DesktopRuntime.logEvent("dwm darkMode: failed ${it.javaClass.simpleName}: ${it.message}")
        }
    }
}
