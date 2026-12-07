package com.labteto.dshmobile.desktop.res

import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The desktop counterpart of Android's resource table.
 *
 * `desktop/tools/gen_desktop_res.py` emits `strings.json` from `app/src/main/res`, so the Windows
 * build shows the same 935 strings in the same 11 locales as the Android app. `R.string.*` ids are
 * the ones the generated `R.kt` declares.
 */
object DshRes {

    private const val DEFAULT_LOCALE = "en"

    private val available: Set<String>
    private val strings: Map<String, Map<Int, String>>
    private val plurals: Map<String, Map<Int, Map<String, String>>>

    init {
        val text = DshRes::class.java.getResourceAsStream("/dsh-res/strings.json")
            ?.use { it.readBytes().decodeToString() }
            ?: error("dsh-res/strings.json is missing from the desktop resources")

        val root = Json.parseToJsonElement(text).jsonObject

        strings = (root["strings"] as? JsonObject)?.mapValues { (_, entries) ->
            entries.jsonObject.entries.associate { (id, value) -> id.toInt() to value.jsonPrimitive.content }
        } ?: emptyMap()

        plurals = (root["plurals"] as? JsonObject)?.mapValues { (_, entries) ->
            entries.jsonObject.entries.associate { (id, groups) ->
                id.toInt() to groups.jsonObject.entries.associate { (quantity, value) ->
                    quantity to value.jsonPrimitive.content
                }
            }
        } ?: emptyMap()

        available = (strings.keys + plurals.keys).filter { it != DEFAULT_LOCALE }.toSet()
    }

    private val initialJvmLocale: Locale = Locale.getDefault()

    /** The language tag the process starts with, mapped onto one of the shipped locales. */
    val deviceLocale: String by lazy {
        resolveLocaleTag(initialJvmLocale)
    }

    /** Currently active locale tag (updated whenever the user changes the in-app language). */
    @Volatile
    var activeLocale: String = deviceLocale
        private set

    fun resolveLocaleTag(locale: Locale): String {
        val tag = locale.toLanguageTag()
        return when {
            available.contains(tag) -> tag
            tag.startsWith("zh", ignoreCase = true) -> "zh-CN"
            else -> available.firstOrNull { it.equals(locale.language, ignoreCase = true) } ?: DEFAULT_LOCALE
        }
    }

    /**
     * Applies an optional BCP-47 language tag override (or `null`/blank to follow the OS locale),
     * updating both [activeLocale] and JVM default [Locale] so Compose Resources and formatters agree.
     */
    fun applyLocaleOverride(overrideTag: String?): Locale {
        val effective = if (overrideTag.isNullOrBlank()) {
            initialJvmLocale
        } else {
            val normalized = overrideTag.trim().replace('_', '-')
            val parsed = Locale.forLanguageTag(normalized)
            if (parsed.language.isNullOrBlank()) initialJvmLocale else parsed
        }
        activeLocale = resolveLocaleTag(effective)
        if (Locale.getDefault() != effective) {
            Locale.setDefault(effective)
        }
        return effective
    }

    fun string(id: Int, locale: String, args: Array<out Any?>): String {
        val raw = lookup(strings, locale, id) ?: return "«$id»"
        return if (args.isEmpty()) raw else format(raw, locale, args)
    }

    fun plural(id: Int, count: Int, locale: String, args: Array<out Any?>): String {
        val groups = lookup(plurals, locale, id) ?: return "«plurals:$id»"
        val quantity = pluralQuantity(count, languageOf(locale))
        val raw = groups[quantity] ?: groups["other"] ?: groups.values.firstOrNull() ?: return "«plurals:$id»"
        val effectiveArgs: Array<out Any?> = if (args.isEmpty()) arrayOf(count) else args
        return format(raw, locale, effectiveArgs)
    }

    fun fontFile(id: Int): String? = fontFiles[id]

    fun imageFile(id: Int): String? = imageFiles[id]

    private fun <T> lookup(table: Map<String, Map<Int, T>>, locale: String, id: Int): T? {
        table[locale]?.get(id)?.let { return it }
        val language = languageOf(locale)
        table.entries.firstOrNull { languageOf(it.key) == language }?.value?.get(id)?.let { return it }
        return table[DEFAULT_LOCALE]?.get(id)
    }

    private fun languageOf(locale: String): String =
        locale.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)

    private fun format(raw: String, locale: String, args: Array<out Any?>): String =
        try {
            String.format(Locale.forLanguageTag(locale.replace('_', '-')), raw, *args)
        } catch (_: Exception) {
            raw
        }

    /**
     * CLDR plural category for the shipped languages. Android gets this from ICU; the desktop build
     * has no ICU, and the app only counts integers, so the rules below cover the app's cases.
     */
    private fun pluralQuantity(count: Int, language: String): String {
        val n = kotlin.math.abs(count)
        return when (language) {
            "ar" -> when {
                n == 0 -> "zero"
                n == 1 -> "one"
                n == 2 -> "two"
                n % 100 in 3..10 -> "few"
                n % 100 in 11..99 -> "many"
                else -> "other"
            }
            "ru" -> when {
                n % 10 == 1 && n % 100 != 11 -> "one"
                n % 10 in 2..4 && n % 100 !in 12..14 -> "few"
                else -> "many"
            }
            "fr", "pt" -> if (n <= 1) "one" else "other"
            "hi", "bn" -> if (n == 0 || n == 1) "one" else "other"
            "ur" -> if (n == 1) "one" else "other"
            "th", "zh" -> "other"
            else -> if (n == 1) "one" else "other"
        }
    }
}

/** The locale the composed UI currently renders in; set once around the app shell. */
val LocalDshLocale = staticCompositionLocalOf { DshRes.deviceLocale }
