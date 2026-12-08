package com.labteto.dshmobile.ui.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.sound.sampled.AudioFormat

class WavFileStoreTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `writeWavFile writes valid 44-byte RIFF PCM header and payload`() {
        val file = File(tempDir.root, "sample.wav")
        val pcm = ByteArray(320) { (it % 127).toByte() }
        val fmt = AudioFormat(16000f, 16, 1, true, false)

        WavFileStore.writeWavFile(file, pcm, fmt)

        val bytes = file.readBytes()
        assertEquals(44 + pcm.size, bytes.size)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        val sampleRate = (bytes[24].toInt() and 0xFF) or ((bytes[25].toInt() and 0xFF) shl 8) or
            ((bytes[26].toInt() and 0xFF) shl 16) or ((bytes[27].toInt() and 0xFF) shl 24)
        assertEquals(16000, sampleRate)
    }

    @Test
    fun `sweepStaleWavFiles deletes only stale dictation wav files`() {
        val dir = tempDir.newFolder("wavs")
        val stale = File(dir, "dsh-dictation-1.wav").apply { writeText("old"); setLastModified(1000L) }
        val fresh = File(dir, "dsh-dictation-2.wav").apply { writeText("new"); setLastModified(100_000L) }
        val unrelated = File(dir, "music.wav").apply { writeText("keep"); setLastModified(1000L) }

        WavFileStore.sweepStaleWavFiles(dirs = listOf(dir), cutoffMs = 50_000L)

        assertFalse(stale.exists())
        assertTrue(fresh.exists())
        assertTrue(unrelated.exists())
    }
}
