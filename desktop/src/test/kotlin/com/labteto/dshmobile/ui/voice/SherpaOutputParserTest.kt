package com.labteto.dshmobile.ui.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SherpaOutputParserTest {

    @Test
    fun `extractJsonText parses structured sherpa output amidst logs`() {
        val raw = """
            Creating recognizer ...
            Elapsed seconds: 0.42
            /tmp/dsh-dictation-123.wav
            {"lang":"<|zh|>","text":"你好世界","timestamps":[0.1,0.2]}
            Done!
        """.trimIndent()
        assertEquals("你好世界", SherpaOutputParser.extractJsonText(raw))
    }

    @Test
    fun `extractJsonText returns null when no json with text field exists`() {
        assertNull(SherpaOutputParser.extractJsonText("plain log\n{\"other\": 1}"))
    }

    @Test
    fun `cleanRecognizedText strips SenseVoice tags and silence hallucinations`() {
        assertEquals("Hello world", SherpaOutputParser.cleanRecognizedText("<|en|><|NEUTRAL|><|Speech|> Hello world "))
        assertEquals("", SherpaOutputParser.cleanRecognizedText("<|zh|>。"))
        assertEquals("", SherpaOutputParser.cleanRecognizedText("..."))
        assertEquals("", SherpaOutputParser.cleanRecognizedText("그."))
        assertEquals("", SherpaOutputParser.cleanRecognizedText("！？，"))
    }

    @Test
    fun `mapSenseVoiceLanguage handles explicit tags and default CJK locale pinning`() {
        assertEquals("zh", SherpaOutputParser.mapSenseVoiceLanguage("zh-CN"))
        assertEquals("yue", SherpaOutputParser.mapSenseVoiceLanguage("zh-HK"))
        assertEquals("en", SherpaOutputParser.mapSenseVoiceLanguage("en_US"))
        assertEquals("auto", SherpaOutputParser.mapSenseVoiceLanguage("fr-FR"))
        // Default null language pins to CJK when app or OS locale is zh/ja/ko, otherwise auto
        assertEquals("zh", SherpaOutputParser.mapSenseVoiceLanguage(null, activeLocaleTag = "zh-CN", systemLanguage = "en"))
        assertEquals("ja", SherpaOutputParser.mapSenseVoiceLanguage(null, activeLocaleTag = "en", systemLanguage = "ja"))
        assertEquals("ko", SherpaOutputParser.mapSenseVoiceLanguage(null, activeLocaleTag = "ko-KR", systemLanguage = "en"))
        assertEquals("auto", SherpaOutputParser.mapSenseVoiceLanguage(null, activeLocaleTag = "en", systemLanguage = "en"))
    }

    @Test
    fun `fallbackPlainText filters sherpa diagnostic lines and wav path`() {
        val stdout = """
            Creating recognizer
            num threads: 4
            /tmp/sample.wav
            ----
            Real time factor: 0.12
            Testing voice recognition
            Done!
        """.trimIndent()
        assertEquals("Testing voice recognition", SherpaOutputParser.fallbackPlainText(stdout, "/tmp/sample.wav"))
    }
}
