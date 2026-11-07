package com.labteto.dshmobile.connection

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.labteto.dshmobile.core.wire.WireJson
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Crypt32Util
import java.util.Base64
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Desktop counterpart of the relay bearer store.
 *
 * The Android build encrypts tokens with an AndroidKeyStore key that needs no user authentication
 * (background reconnects have nobody present). Windows' equivalent is DPAPI: `Crypt32Util` seals the
 * bytes to the current Windows user, so the stored file is useless to another account or a copied
 * disk. On a non-Windows development build there is no DPAPI, and the value falls back to plain
 * Base64 with an explicit `plain:` marker — never silently pretending to be encrypted.
 */
class RelayCredentialStore(
    private val dataStore: DataStore<Preferences>,
) {
    private val serializer = MapSerializer(String.serializer(), String.serializer())

    suspend fun authorization(hostId: String): String? = token(hostId)?.let { "Bearer $it" }

    suspend fun token(hostId: String): String? = blobs()[hostId]?.let(::unprotect)

    suspend fun put(hostId: String, token: String) {
        update { it + (hostId to protect(token)) }
    }

    suspend fun remove(hostId: String) {
        update { it - hostId }
    }

    suspend fun clear() {
        dataStore.edit { it.remove(KEY) }
    }

    private suspend fun blobs(): Map<String, String> {
        val raw = dataStore.data.first()[KEY] ?: return emptyMap()
        return runCatching { WireJson.decodeFromString(serializer, raw) }.getOrDefault(emptyMap())
    }

    private suspend fun update(transform: (Map<String, String>) -> Map<String, String>) {
        dataStore.edit { prefs ->
            val current = prefs[KEY]
                ?.let { runCatching { WireJson.decodeFromString(serializer, it) }.getOrNull() }
                ?: emptyMap()
            prefs[KEY] = WireJson.encodeToString(serializer, transform(current))
        }
    }

    private fun protect(value: String): String {
        val plain = value.toByteArray(Charsets.UTF_8)
        val encoder = Base64.getEncoder()
        if (Platform.isWindows()) {
            val sealed = runCatching { Crypt32Util.cryptProtectData(plain) }.getOrNull()
            if (sealed != null) return DPAPI_PREFIX + encoder.encodeToString(sealed)
        }
        return PLAIN_PREFIX + encoder.encodeToString(plain)
    }

    private fun unprotect(blob: String): String? {
        val decoder = Base64.getDecoder()
        return when {
            blob.startsWith(DPAPI_PREFIX) -> runCatching {
                String(Crypt32Util.cryptUnprotectData(decoder.decode(blob.removePrefix(DPAPI_PREFIX))), Charsets.UTF_8)
            }.getOrNull()
            blob.startsWith(PLAIN_PREFIX) -> runCatching {
                String(decoder.decode(blob.removePrefix(PLAIN_PREFIX)), Charsets.UTF_8)
            }.getOrNull()
            else -> null
        }
    }

    private companion object {
        val KEY = stringPreferencesKey("relay_tokens_json")
        const val DPAPI_PREFIX = "dpapi:"
        const val PLAIN_PREFIX = "plain:"
    }
}
