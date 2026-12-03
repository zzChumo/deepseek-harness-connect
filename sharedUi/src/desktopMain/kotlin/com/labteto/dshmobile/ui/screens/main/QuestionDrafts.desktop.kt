package com.labteto.dshmobile.ui.screens.main

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.labteto.dshmobile.core.wire.WireJson
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

@Composable
internal actual fun rememberQuestionDraftStore(): QuestionDraftStore =
    remember { QuestionDraftStore(DesktopQuestionDraftFile()) }

private class DesktopQuestionDraftFile : QuestionDraftFile {
    private val file: File by lazy {
        val appData = System.getenv("APPDATA")
        val base = if (appData.isNullOrBlank()) {
            File(System.getProperty("user.home"), ".dsh-connect")
        } else {
            File(appData, "DSH Connect")
        }
        File(base, "question-drafts.json")
    }

    override fun getString(key: String): String? =
        (read()[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    override fun contains(key: String): Boolean = key in read()

    override val all: Map<String, *>
        get() = read().mapValues { (_, value) ->
            val primitive = value as? JsonPrimitive
            when {
                primitive == null -> null
                primitive.isString -> primitive.content
                else -> primitive.longOrNull
            }
        }

    override fun apply(changes: Map<String, Any?>) {
        val next = LinkedHashMap(read())
        changes.forEach { (key, value) ->
            when (value) {
                null -> next.remove(key)
                is String -> next[key] = JsonPrimitive(value)
                is Long -> next[key] = JsonPrimitive(value)
                else -> error("a question draft entry is a String or a Long, not ${value::class}")
            }
        }
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(WireJson.encodeToString(JsonObject.serializer(), JsonObject(next)))
        }
    }

    private fun read(): JsonObject {
        if (!file.isFile) return JsonObject(emptyMap())
        return runCatching {
            WireJson.decodeFromString(JsonObject.serializer(), file.readText())
        }.getOrDefault(JsonObject(emptyMap()))
    }
}
