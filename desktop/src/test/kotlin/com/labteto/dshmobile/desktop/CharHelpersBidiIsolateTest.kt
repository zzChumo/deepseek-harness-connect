package com.labteto.dshmobile.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.CharHelpers_jvmKt
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.labteto.dshmobile.ui.screens.main.technicalDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CharHelpersBidiIsolateTest {

    @Test
    fun bidiIsolatesDoNotThrowAndPreserveOriginalClassification() {
        // JDK 9+ Unicode Bidi Isolate controls (directionality 19..22), which crash Kotlin 2.3's
        // CharDirectionality.valueOf(Int) in upstream Compose Desktop 1.11.1.
        val isolates = intArrayOf(0x2066, 0x2067, 0x2068, 0x2069)
        for (cp in isolates) {
            assertFalse("U+${cp.toString(16)} must not be NSM", CharHelpers_jvmKt.isNonSpacingMark(cp))
            assertFalse("U+${cp.toString(16)} must not be neutral", CharHelpers_jvmKt.isNeutralDirection(cp))
            assertEquals("U+${cp.toString(16)} must have StrongDirectionType.None (0)", 0, CharHelpers_jvmKt.strongDirectionType(cp))
        }
    }

    @Test
    fun standardCharacterDirectionalitiesMatchExpectedSemantics() {
        // Strong LTR (1), RTL (2), RTL Arabic (2), None (0)
        assertEquals(1, CharHelpers_jvmKt.strongDirectionType('A'.code))
        assertEquals(1, CharHelpers_jvmKt.strongDirectionType('能'.code))
        assertEquals(2, CharHelpers_jvmKt.strongDirectionType('\u05D0'.code)) // Hebrew Alef
        assertEquals(2, CharHelpers_jvmKt.strongDirectionType('\u0627'.code)) // Arabic Alef
        assertEquals(0, CharHelpers_jvmKt.strongDirectionType(' '.code))
        assertEquals(0, CharHelpers_jvmKt.strongDirectionType('@'.code))

        // Neutral: whitespace, other neutrals, boundary neutral
        assertTrue(CharHelpers_jvmKt.isNeutralDirection(' '.code))
        assertTrue(CharHelpers_jvmKt.isNeutralDirection('@'.code))
        assertTrue(CharHelpers_jvmKt.isNeutralDirection(0x200B)) // ZWSP (boundary neutral)
        assertFalse(CharHelpers_jvmKt.isNeutralDirection('A'.code))

        // Non-spacing mark
        assertTrue(CharHelpers_jvmKt.isNonSpacingMark(0x0301)) // Combining acute accent
        assertFalse(CharHelpers_jvmKt.isNonSpacingMark('A'.code))
    }

    @Test
    fun skiaParagraphGetOffsetForPositionHandlesTechnicalDisplayMention() {
        val text = technicalDisplay("@能工智人")
        assertTrue(text.startsWith("\u2066") && text.endsWith("\u2069"))
        val paragraph = Paragraph(
            text = text,
            style = TextStyle(fontSize = 14.sp),
            constraints = Constraints(maxWidth = 600),
            density = Density(1f),
            fontFamilyResolver = createFontFamilyResolver(),
        )
        // Sweep across the entire rendered line including the leading LRI (\u2066) and trailing PDI (\u2069).
        var x = 0f
        while (x <= paragraph.maxIntrinsicWidth + 40f) {
            val offset = paragraph.getOffsetForPosition(Offset(x, paragraph.height / 2f))
            assertTrue("offset $offset out of bounds for length ${text.length}", offset in 0..text.length)
            x += 4f
        }
    }
}
