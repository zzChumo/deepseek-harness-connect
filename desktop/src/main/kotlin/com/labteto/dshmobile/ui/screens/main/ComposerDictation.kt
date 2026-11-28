package com.labteto.dshmobile.ui.screens.main

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.input.TextFieldValue

@Immutable
internal class DictationConfig(
    val languageChoice: String? = null,
    val appLanguage: String? = null,
    val noticeSeen: Boolean = true,
    val sessionKey: Any? = null,
    val toggleTick: Int = 0,
    val onNoticeSeen: () -> Unit = {},
    val onLanguageChoice: (String?) -> Unit = {},
    val engineFactory: Any? = null,
) : ComposerVoiceSource {
    @Composable
    override fun rememberVoice(enabled: Boolean, onInsert: (spoken: String) -> Unit): ComposerVoice? = null

    override fun insert(draft: String, cursor: Int, spoken: String): TextFieldValue? = null
}
