package com.labteto.dshmobile.desktop

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Android app's DataStore<Preferences>, reimplemented over one file.
 *
 * The type is what matters: `HostsStore`, `HarnessSessionStore` and `RelayCredentialStore` are
 * written against `DataStore<Preferences>` and are reused verbatim, so the desktop only has to
 * provide the storage. Values are stored one per line with a type tag; enough for the maps of
 * strings and booleans the app actually persists.
 */
class DesktopPreferencesStore(private val file: File) : DataStore<Preferences> {

    private val lock = Mutex()
    private val state = MutableStateFlow<Preferences>(emptyPreferences())

    override val data: Flow<Preferences> = state.asStateFlow()

    init {
        state.value = load()
    }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = lock.withLock {
        val next = transform(state.value)
        persist(next)
        state.value = next
        next
    }

    private fun load(): Preferences {
        if (!file.isFile) return emptyPreferences()
        val prefs = mutablePreferencesOf()
        runCatching {
            file.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val parts = line.split('\u0001', limit = 3)
                if (parts.size != 3) return@forEachLine
                val (type, name, encoded) = parts
                when (type) {
                    "s" -> prefs[stringPreferencesKey(name)] = encoded
                    "b" -> prefs[booleanPreferencesKey(name)] = encoded.toBooleanStrictOrNull() ?: false
                    "i" -> prefs[intPreferencesKey(name)] = encoded.toIntOrNull() ?: 0
                    "l" -> prefs[longPreferencesKey(name)] = encoded.toLongOrNull() ?: 0L
                    "f" -> prefs[floatPreferencesKey(name)] = encoded.toFloatOrNull() ?: 0f
                }
            }
        }
        return prefs
    }

    private fun persist(prefs: Preferences) {
        file.parentFile?.mkdirs()
        file.bufferedWriter().use { writer ->
            for ((key, value) in prefs.asMap()) {
                val name = key.name
                when (value) {
                    is String -> writer.write("s\u0001$name\u0001${value.replace("\u0001", " ")}\n")
                    is Boolean -> writer.write("b\u0001$name\u0001$value\n")
                    is Int -> writer.write("i\u0001$name\u0001$value\n")
                    is Long -> writer.write("l\u0001$name\u0001$value\n")
                    is Float -> writer.write("f\u0001$name\u0001$value\n")
                }
            }
        }
    }
}
