package com.labteto.dshmobile.desktop

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopPreferencesStoreTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `persists and reloads multiline strings, special characters, and primitives atomically`() = runTest {
        val file = File(tempDir.root, "prefs.dat")
        val kStr = stringPreferencesKey("multiline")
        val kBool = booleanPreferencesKey("flag")
        val kInt = intPreferencesKey("count")
        val kLong = longPreferencesKey("ts")
        val kFloat = floatPreferencesKey("ratio")
        val weird = "line1\nline2\r\npath\\to\\file\u0001delim"

        val store1 = DesktopPreferencesStore(file)
        store1.edit { prefs ->
            prefs[kStr] = weird
            prefs[kBool] = true
            prefs[kInt] = 42
            prefs[kLong] = 9_876_543_210L
            prefs[kFloat] = 1.75f
        }

        val store2 = DesktopPreferencesStore(file)
        val loaded = store2.data.first()
        assertEquals(weird, loaded[kStr])
        assertEquals(true, loaded[kBool])
        assertEquals(42, loaded[kInt])
        assertEquals(9_876_543_210L, loaded[kLong])
        assertEquals(1.75f, loaded[kFloat]!!, 0.0001f)
    }

    @Test
    fun `loads legacy unescaped s-tagged preference lines cleanly`() = runTest {
        val file = File(tempDir.root, "legacy.dat")
        file.writeText("s\u0001host\u0001https://example.com\nb\u0001dark\u0001true\n", Charsets.UTF_8)

        val store = DesktopPreferencesStore(file)
        val loaded = store.data.first()
        assertEquals("https://example.com", loaded[stringPreferencesKey("host")])
        assertEquals(true, loaded[booleanPreferencesKey("dark")])
    }

    @Test
    fun `FileSharedPreferences all getter reflects live mutations`() {
        val prefs = FileSharedPreferences(tempDir.root, "screen-cache")
        assertTrue(prefs.all.isEmpty())

        prefs.edit().putString("draft", "hello").putInt("tab", 2).commit()
        assertEquals("hello", prefs.getString("draft", null))
        assertEquals(2, prefs.getInt("tab", 0))
        assertEquals("hello", prefs.all["draft"])
        assertTrue(prefs.contains("tab"))

        prefs.edit().remove("draft").commit()
        assertTrue("draft" !in prefs.all)
    }
}
