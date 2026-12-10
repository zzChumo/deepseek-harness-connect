package com.labteto.dshmobile.ui.voice

import com.labteto.dshmobile.desktop.res.DshRes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * Pure parsing and language-mapping helpers for `sherpa-onnx-offline` output and SenseVoice flags.
 */
internal object SherpaOutputParser {

    private val SENSE_VOICE_TAG_REGEX = Regex("<\\|[^|]+\\|>")
    private val SILENCE_HALLUCINATIONS = setOf(
        ".", "。", ",", "，", "?", "？", "!", "！", "그.", "그", "어.", "어", "...",
    )
    private const val PUNCTUATION_ONLY_CHARS =
        ".,?!~`@#$%^&*()_+-=[]{}|;:'\"<>/\\ \t\r\n\u3002\uFF0C\uFF1F\uFF01\u3001"

    fun mapSenseVoiceLanguage(
        language: String?,
        activeLocaleTag: String = DshRes.activeLocale,
        systemLanguage: String = Locale.getDefault().language,
    ): String {
        val raw = language?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        if (raw != null) {
            if (raw == "yue" || raw == "zh-hk" || raw == "zh_hk" || raw == "zh-yue" || raw == "zh_yue") {
                return "yue"
            }
            val code = raw.split('-', '_').firstOrNull()
            return when (code) {
                "zh", "en", "ja", "ko", "yue" -> code
                else -> "auto"
            }
        }
        // When dictation language is left on default ("Follow app / device"), pin to CJK if the
        // active app UI or OS locale is zh/ja/ko: SenseVoiceSmall's `auto` LID frequently
        // misclassifies short Chinese utterances as English. Keep `auto` on English/other locales
        // so multilingual users are not locked out of Chinese.
        val activeTag = activeLocaleTag.lowercase(Locale.ROOT)
        val sysLang = systemLanguage.lowercase(Locale.ROOT)
        return when {
            activeTag.startsWith("zh") || sysLang == "zh" -> "zh"
            activeTag.startsWith("ja") || sysLang == "ja" -> "ja"
            activeTag.startsWith("ko") || sysLang == "ko" -> "ko"
            else -> "auto"
        }
    }

    /** Extracts `"text"` from a structured sherpa-onnx JSON line; returns null if no JSON result is present. */
    fun extractJsonText(output: String): String? {
        if (output.isBlank()) return null
        for (rawLine in output.lines()) {
            val line = rawLine.trim()
            val openBrace = line.indexOf('{')
            val closeBrace = line.lastIndexOf('}')
            if (openBrace >= 0 && closeBrace > openBrace) {
                val candidate = line.substring(openBrace, closeBrace + 1)
                val parsed = runCatching {
                    val obj = Json.parseToJsonElement(candidate).jsonObject
                    if ("text" in obj) obj["text"]?.jsonPrimitive?.contentOrNull ?: "" else null
                }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        return null
    }

    fun fallbackPlainText(stdout: String, wavPath: String): String {
        if (stdout.isBlank()) return ""
        val lines = stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val filtered = lines.filterNot { line ->
            line == wavPath ||
                line == "----" ||
                line.startsWith("[") ||
                line.startsWith("{") ||
                line.startsWith("Done!", ignoreCase = true) ||
                line.startsWith("Started", ignoreCase = true) ||
                line.startsWith("Creating recognizer", ignoreCase = true) ||
                line.startsWith("num threads:", ignoreCase = true) ||
                line.startsWith("decoding method:", ignoreCase = true) ||
                line.startsWith("Elapsed seconds:", ignoreCase = true) ||
                line.startsWith("Real time factor", ignoreCase = true) ||
                line.contains(".cc:") ||
                line.contains(".h:")
        }
        return filtered.lastOrNull().orEmpty()
    }

    fun cleanRecognizedText(raw: String): String {
        val stripped = raw.replace(SENSE_VOICE_TAG_REGEX, "").trim()
        if (stripped in SILENCE_HALLUCINATIONS) return ""
        if (stripped.all { it in PUNCTUATION_ONLY_CHARS }) return ""
        return stripped
    }
}
