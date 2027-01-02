package com.labteto.dshmobile.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.LocalSystemTheme
import androidx.compose.ui.SystemTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsThemeTokens
import com.labteto.dshmobile.ui.theme.DshTheme
import com.labteto.dshmobile.ui.theme.ThemePreference
import com.sun.jna.Memory
import com.sun.jna.Pointer
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import org.jetbrains.skiko.SystemTheme as SkikoSystemTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopSystemThemeTest {

    private class FakeSystemThemeSource(
        @Volatile var currentTheme: SystemTheme = SystemTheme.Light,
    ) : SystemThemeSource {
        var callback: ((SystemTheme) -> Unit)? = null
        val startCount = AtomicInteger(0)
        val stopCount = AtomicInteger(0)

        override fun current(): SystemTheme = currentTheme

        override fun start(onChanged: (SystemTheme) -> Unit) {
            startCount.incrementAndGet()
            callback = onChanged
        }

        override fun stop() {
            stopCount.incrementAndGet()
            callback = null
        }

        fun emit(theme: SystemTheme) {
            currentTheme = theme
            callback?.invoke(theme)
        }
    }

    private val originalFactory = DesktopSystemTheme.sourceFactory

    @After
    fun tearDown() {
        DesktopSystemTheme.sourceFactory = originalFactory
        DesktopSystemTheme.resetForTest()
    }

    @Test
    fun pureParsersHandleValidAndEdgeInputs() {
        assertEquals(SystemTheme.Dark, parsePortalColorScheme(1L))
        assertEquals(SystemTheme.Light, parsePortalColorScheme(2L))
        assertEquals(SystemTheme.Unknown, parsePortalColorScheme(0L))
        assertEquals(SystemTheme.Unknown, parsePortalColorScheme(null))
        assertEquals(SystemTheme.Unknown, parsePortalColorScheme(42L))

        assertEquals(SystemTheme.Dark, parseWindowsAppsUseLightTheme(0))
        assertEquals(SystemTheme.Light, parseWindowsAppsUseLightTheme(1))
        assertEquals(SystemTheme.Unknown, parseWindowsAppsUseLightTheme(null))
        assertEquals(SystemTheme.Unknown, parseWindowsAppsUseLightTheme(2))

        assertEquals(SystemTheme.Dark, parseGsettingsColorScheme("'prefer-dark'\n"))
        assertEquals(SystemTheme.Light, parseGsettingsColorScheme("'prefer-light'"))
        assertEquals(SystemTheme.Light, parseGsettingsColorScheme("'default'\n"))
        assertEquals(SystemTheme.Light, parseGsettingsColorScheme("default"))
        assertEquals(SystemTheme.Unknown, parseGsettingsColorScheme("No such key 'color-scheme'"))
        assertEquals(SystemTheme.Unknown, parseGsettingsColorScheme("default error occurred"))
        assertEquals(SystemTheme.Unknown, parseGsettingsColorScheme(""))
        assertEquals(SystemTheme.Unknown, parseGsettingsColorScheme(null))

        assertTrue(isImmersiveColorSetChange("ImmersiveColorSet"))
        assertTrue(isImmersiveColorSetChange("immersivecolorset"))
        assertFalse(isImmersiveColorSetChange("Environment"))
        assertFalse(isImmersiveColorSetChange(null))

        assertEquals(SystemTheme.Dark, skikoThemeToCompose(SkikoSystemTheme.DARK))
        assertEquals(SystemTheme.Light, skikoThemeToCompose(SkikoSystemTheme.LIGHT))
        assertEquals(SystemTheme.Unknown, skikoThemeToCompose(SkikoSystemTheme.UNKNOWN))
    }

    @Test
    fun stateFlowTracksStartEmitRefreshAndStop() {
        val fake = FakeSystemThemeSource(currentTheme = SystemTheme.Dark)
        DesktopSystemTheme.sourceFactory = { fake }

        DesktopSystemTheme.start()
        assertEquals(1, fake.startCount.get())
        assertEquals(SystemTheme.Dark, DesktopSystemTheme.state.value)

        // Second start is a no-op while active.
        DesktopSystemTheme.start()
        assertEquals(1, fake.startCount.get())

        // Live push transitions including explicit Unknown (portal value 0).
        fake.emit(SystemTheme.Light)
        assertEquals(SystemTheme.Light, DesktopSystemTheme.state.value)

        fake.emit(SystemTheme.Dark)
        assertEquals(SystemTheme.Dark, DesktopSystemTheme.state.value)

        fake.emit(SystemTheme.Unknown)
        assertEquals(SystemTheme.Unknown, DesktopSystemTheme.state.value)

        // Pull refresh ignores Unknown so a transient read error cannot overwrite a known value.
        fake.emit(SystemTheme.Dark)
        fake.currentTheme = SystemTheme.Unknown
        DesktopSystemTheme.refreshFromPlatform()
        assertEquals(SystemTheme.Dark, DesktopSystemTheme.state.value)

        fake.currentTheme = SystemTheme.Light
        DesktopSystemTheme.refreshFromPlatform()
        assertEquals(SystemTheme.Light, DesktopSystemTheme.state.value)

        DesktopSystemTheme.stop()
        assertEquals(1, fake.stopCount.get())
        // Emitting after stop has no listener attached.
        fake.emit(SystemTheme.Dark)
        assertEquals(SystemTheme.Light, DesktopSystemTheme.state.value)
    }

    @Test
    fun libdbusPortalSignalAndReadReplyUnwrapNestedAndSingleVariants() {
        val lib = LinuxDbus.loadedLib ?: return

        fun appendNestedUint32(iter: Pointer, value: Int, depth: Int) {
            if (depth == 0) {
                assertTrue(LinuxDbus.appendUint32(lib, iter, value))
                return
            }
            val sig = "v".repeat(depth - 1) + "u"
            val sub = Memory(LinuxDbus.DBUS_ITER_SIZE)
            assertTrue(lib.dbus_message_iter_open_container(iter, LinuxDbus.DBUS_TYPE_VARIANT, sig, sub) != 0)
            appendNestedUint32(sub, value, depth - 1)
            assertTrue(lib.dbus_message_iter_close_container(iter, sub) != 0)
        }

        fun buildSettingChanged(ns: String, key: String, value: Int, nesting: Int): Pointer {
            val sig = lib.dbus_message_new_signal(
                PORTAL_DESKTOP_PATH,
                PORTAL_SETTINGS_IFACE,
                "SettingChanged",
            )
            assertNotNull(sig)
            val iter = Memory(LinuxDbus.DBUS_ITER_SIZE)
            lib.dbus_message_iter_init_append(sig!!, iter)
            assertTrue(LinuxDbus.appendString(lib, iter, ns))
            assertTrue(LinuxDbus.appendString(lib, iter, key))
            appendNestedUint32(iter, value, nesting)
            return sig
        }

        fun buildSettingChangedWithString(ns: String, key: String, value: String): Pointer {
            val sig = lib.dbus_message_new_signal(
                PORTAL_DESKTOP_PATH,
                PORTAL_SETTINGS_IFACE,
                "SettingChanged",
            )!!
            val iter = Memory(LinuxDbus.DBUS_ITER_SIZE)
            lib.dbus_message_iter_init_append(sig, iter)
            assertTrue(LinuxDbus.appendString(lib, iter, ns))
            assertTrue(LinuxDbus.appendString(lib, iter, key))
            val sub = Memory(LinuxDbus.DBUS_ITER_SIZE)
            assertTrue(lib.dbus_message_iter_open_container(iter, LinuxDbus.DBUS_TYPE_VARIANT, "s", sub) != 0)
            assertTrue(LinuxDbus.appendString(lib, sub, value))
            assertTrue(lib.dbus_message_iter_close_container(iter, sub) != 0)
            return sig
        }

        // Single variant v(u) and nested variant v(v(u)).
        val cases = listOf(
            Triple(1, 1, SystemTheme.Dark),
            Triple(2, 1, SystemTheme.Light),
            Triple(0, 1, SystemTheme.Unknown),
            Triple(1, 2, SystemTheme.Dark),
            Triple(2, 2, SystemTheme.Light),
            Triple(0, 2, SystemTheme.Unknown),
        )
        for ((value, nesting, expected) in cases) {
            val msg = buildSettingChanged(PORTAL_APPEARANCE_NAMESPACE, PORTAL_COLOR_SCHEME_KEY, value, nesting)
            try {
                assertEquals(
                    "Expected $expected for value=$value nesting=$nesting",
                    expected,
                    parsePortalSettingChanged(lib, msg),
                )
            } finally {
                lib.dbus_message_unref(msg)
            }
        }

        // Wrong namespace / key / payload type are ignored.
        val wrongNs = buildSettingChanged("org.gnome.desktop.interface", PORTAL_COLOR_SCHEME_KEY, 1, 1)
        val wrongKey = buildSettingChanged(PORTAL_APPEARANCE_NAMESPACE, "accent-color", 1, 1)
        val wrongType = buildSettingChangedWithString(PORTAL_APPEARANCE_NAMESPACE, PORTAL_COLOR_SCHEME_KEY, "prefer-dark")
        try {
            assertNull(parsePortalSettingChanged(lib, wrongNs))
            assertNull(parsePortalSettingChanged(lib, wrongKey))
            assertNull(parsePortalSettingChanged(lib, wrongType))
        } finally {
            lib.dbus_message_unref(wrongNs)
            lib.dbus_message_unref(wrongKey)
            lib.dbus_message_unref(wrongType)
        }

        // Settings.Read reply parsing for both v(v(u)) and v(u).
        for ((value, nesting, expected) in listOf(
            Triple(1, 2, SystemTheme.Dark),
            Triple(2, 1, SystemTheme.Light),
        )) {
            val reply = lib.dbus_message_new_signal(PORTAL_DESKTOP_PATH, PORTAL_SETTINGS_IFACE, "ReadReply")!!
            try {
                val iter = Memory(LinuxDbus.DBUS_ITER_SIZE)
                lib.dbus_message_iter_init_append(reply, iter)
                appendNestedUint32(iter, value, nesting)
                assertEquals(expected, parsePortalReadReply(lib, reply))
            } finally {
                lib.dbus_message_unref(reply)
            }
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun composeThemeUpdatesLiveForSystemAndIgnoresChangesForManualModes() {
        val fake = FakeSystemThemeSource(currentTheme = SystemTheme.Light)
        DesktopSystemTheme.sourceFactory = { fake }
        DesktopSystemTheme.start()

        var systemBg: Color? = null
        var lightBg: Color? = null
        var darkBg: Color? = null

        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 128, height = 128, density = Density(1f)) {
                val current by DesktopSystemTheme.state.collectAsState()
                CompositionLocalProvider(LocalSystemTheme provides current) {
                    DshTheme(ThemePreference.SYSTEM) {
                        systemBg = DsTheme.colors.bgBase
                    }
                    DshTheme(ThemePreference.LIGHT) {
                        lightBg = DsTheme.colors.bgBase
                    }
                    DshTheme(ThemePreference.DARK) {
                        darkBg = DsTheme.colors.bgBase
                    }
                }
            }
            try {
                scene.render(0L)
                assertEquals(DsThemeTokens.light.bgBase, systemBg)
                assertEquals(DsThemeTokens.light.bgBase, lightBg)
                assertEquals(DsThemeTokens.dark.bgBase, darkBg)

                fake.emit(SystemTheme.Dark)
                scene.render(16_000_000L)
                assertEquals(DsThemeTokens.dark.bgBase, systemBg)
                assertEquals(DsThemeTokens.light.bgBase, lightBg)
                assertEquals(DsThemeTokens.dark.bgBase, darkBg)

                fake.emit(SystemTheme.Unknown)
                scene.render(32_000_000L)
                assertEquals(DsThemeTokens.light.bgBase, systemBg)
                assertEquals(DsThemeTokens.light.bgBase, lightBg)
                assertEquals(DsThemeTokens.dark.bgBase, darkBg)
            } finally {
                scene.close()
            }
        }
    }
}
