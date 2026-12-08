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
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
 * provide the storage. Values are stored one per line with a type tag; strings are escaped for
 * newlines and delimiters and persisted via atomic temp-file replacement.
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
            file.forEachLine(Charsets.UTF_8) { line ->
                if (line.isBlank()) return@forEachLine
                val parts = line.split('\u0001', limit = 3)
                if (parts.size != 3) return@forEachLine
                val (type, name, encoded) = parts
                when (type) {
                    // "S" is escaped string; "s" is legacy unescaped format kept readable on upgrade.
                    "S" -> prefs[stringPreferencesKey(name)] = unescapeValue(encoded)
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
        val parent = file.parentFile
        parent?.mkdirs()
        val tmp = File(parent ?: File("."), "${file.name}.tmp")
        tmp.bufferedWriter(Charsets.UTF_8).use { writer ->
            for ((key, value) in prefs.asMap()) {
                val name = key.name
                when (value) {
                    is String -> writer.write("S\u0001$name\u0001${escapeValue(value)}\n")
                    is Boolean -> writer.write("b\u0001$name\u0001$value\n")
                    is Int -> writer.write("i\u0001$name\u0001$value\n")
                    is Long -> writer.write("l\u0001$name\u0001$value\n")
                    is Float -> writer.write("f\u0001$name\u0001$value\n")
                }
            }
        }
        try {
            Files.move(
                tmp.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    internal companion object {
        internal fun escapeValue(raw: String): String = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\u0001' -> append("\\1")
                    else -> append(ch)
                }
            }
        }

        internal fun unescapeValue(encoded: String): String = buildString(encoded.length) {
            var i = 0
            while (i < encoded.length) {
                val ch = encoded[i]
                if (ch == '\\' && i + 1 < encoded.length) {
                    when (encoded[i + 1]) {
                        '\\' -> { append('\\'); i += 2 }
                        'n' -> { append('\n'); i += 2 }
                        'r' -> { append('\r'); i += 2 }
                        '1' -> { append('\u0001'); i += 2 }
                        else -> { append(ch); i++ }
                    }
                } else {
                    append(ch)
                    i++
                }
            }
        }
    }
}
