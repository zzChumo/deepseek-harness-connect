package com.labteto.dshmobile.desktop

import android.content.SharedPreferences
import java.io.File
import java.util.Properties

/**
 * A `SharedPreferences` backed by one properties file. The app uses these for small screen-level
 * caches (drafts, theme mirror), never for data that has to survive a reinstall.
 */
internal class FileSharedPreferences(prefsDir: File, name: String) : SharedPreferences {
    private val file = File(prefsDir, "$name.properties")
    private val lock = Any()
    private val values = Properties().apply {
        if (file.isFile) runCatching { file.inputStream().use { load(it) } }
    }

    private fun commitNow() {
        runCatching { file.outputStream().use { values.store(it, null) } }
    }

    override fun getString(key: String, defValue: String?): String? = synchronized(lock) {
        values.getProperty(key) ?: defValue
    }

    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = synchronized(lock) {
        values.getProperty("$key#set")?.split('\u0000')?.toSet() ?: defValues
    }

    override fun getInt(key: String, defValue: Int): Int = synchronized(lock) {
        values.getProperty("$key#int")?.toIntOrNull() ?: defValue
    }

    override fun getLong(key: String, defValue: Long): Long = synchronized(lock) {
        values.getProperty("$key#long")?.toLongOrNull() ?: defValue
    }

    override fun getFloat(key: String, defValue: Float): Float = synchronized(lock) {
        values.getProperty("$key#float")?.toFloatOrNull() ?: defValue
    }

    override fun getBoolean(key: String, defValue: Boolean): Boolean = synchronized(lock) {
        values.getProperty("$key#bool")?.toBooleanStrictOrNull() ?: defValue
    }

    override fun contains(key: String): Boolean = synchronized(lock) {
        values.containsKey(key) || values.keys.any { it.toString().startsWith("$key#") }
    }

    override val all: Map<String, *>
        get() = synchronized(lock) {
            values.entries.associate { it.key.toString() to it.value }
        }

    override fun edit(): SharedPreferences.Editor = EditorImpl()

    private inner class EditorImpl : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, String?>()
        private var clearFirst = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putStringSet(key: String, values: Set<String>?): SharedPreferences.Editor {
            pending["$key#set"] = values?.joinToString("\u0000"); return this
        }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor { pending["$key#int"] = value.toString(); return this }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor { pending["$key#long"] = value.toString(); return this }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor { pending["$key#float"] = value.toString(); return this }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { pending["$key#bool"] = value.toString(); return this }
        override fun remove(key: String): SharedPreferences.Editor { pending[key] = null; return this }
        override fun clear(): SharedPreferences.Editor { clearFirst = true; return this }

        override fun commit(): Boolean = applyNow()
        override fun apply() { applyNow() }

        private fun applyNow(): Boolean = synchronized(lock) {
            if (clearFirst) values.clear()
            for ((key, value) in pending) {
                if (value == null) {
                    values.keys.remove(key)
                    values.keys.removeIf { it.toString().startsWith("$key#") }
                } else {
                    values.setProperty(key, value)
                }
            }
            pending.clear()
            clearFirst = false
            commitNow()
            true
        }
    }
}
