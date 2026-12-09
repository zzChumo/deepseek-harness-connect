package com.labteto.dshmobile.ui.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.sound.sampled.AudioFormat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SpeechAudioPreprocessorTest {

    private fun pcm16Le(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val s = samples[i].toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun sinePcm(rate: Int, freqHz: Double, durationSec: Double, amp: Double, dcOffset: Double = 0.0): ShortArray {
        val n = (rate * durationSec).toInt()
        return ShortArray(n) { i ->
            val v = dcOffset + amp * sin(2.0 * PI * freqHz * i / rate)
            v.toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    @Test
    fun `48kHz mono sine decimates cleanly to 16kHz and passes speech check`() {
        val fmt = AudioFormat(48000f, 16, 1, true, false)
        val raw = pcm16Le(sinePcm(48000, 600.0, 0.5, 5000.0))
        val res = SpeechAudioPreprocessor.preprocessTo16kMono(raw, fmt)
        assertEquals("mono", res.channelMode)
        // 0.5s at 16 kHz = 8000 samples = 16000 bytes
        assertEquals(16000, res.pcmBytes.size)
        assertTrue(SpeechAudioPreprocessor.isEffectiveSpeech(res.pcmBytes, res.peak, res.activeSamples))
    }

    @Test
    fun `out-of-phase stereo picks single channel instead of cancelling`() {
        val n = 48000 / 2 // 0.5s at 48 kHz
        val interleaved = ShortArray(n * 2)
        for (i in 0 until n) {
            val s = (4000.0 * sin(2.0 * PI * 500.0 * i / 48000.0)).toInt().toShort()
            interleaved[i * 2] = s
            interleaved[i * 2 + 1] = (-s).toShort()
        }
        val fmt = AudioFormat(48000f, 16, 2, true, false)
        val res = SpeechAudioPreprocessor.preprocessTo16kMono(pcm16Le(interleaved), fmt)
        assertTrue(res.channelMode == "stereo-ch0" || res.channelMode == "stereo-ch1")
        assertTrue("Expected preserved signal peak, got ${res.peak}", res.peak > 2000)
    }

    @Test
    fun `in-phase balanced stereo merges channels`() {
        val n = 48000 / 2
        val interleaved = ShortArray(n * 2)
        for (i in 0 until n) {
            val s = (4000.0 * sin(2.0 * PI * 500.0 * i / 48000.0)).toInt().toShort()
            interleaved[i * 2] = s
            interleaved[i * 2 + 1] = s
        }
        val fmt = AudioFormat(48000f, 16, 2, true, false)
        val res = SpeechAudioPreprocessor.preprocessTo16kMono(pcm16Le(interleaved), fmt)
        assertEquals("stereo-merge", res.channelMode)
        assertTrue(res.peak > 2000)
    }

    @Test
    fun `high pass filter attenuates DC and 50Hz hum while passing 1kHz speech`() {
        val dcAndHum = DoubleArray(8000) { i -> 5000.0 + 3000.0 * sin(2.0 * PI * 50.0 * i / 16000.0) }
        SpeechAudioPreprocessor.applyHighPass85Hz(dcAndHum, 16000.0)
        // Inspect steady-state tail (second half)
        val tailMax = dcAndHum.drop(4000).maxOf { abs(it) }
        assertTrue("Expected 50Hz+DC attenuated below 1200, got $tailMax", tailMax < 1200.0)

        val speechTone = DoubleArray(8000) { i -> 3000.0 * sin(2.0 * PI * 1000.0 * i / 16000.0) }
        SpeechAudioPreprocessor.applyHighPass85Hz(speechTone, 16000.0)
        val speechMax = speechTone.drop(4000).maxOf { abs(it) }
        assertTrue("Expected 1kHz tone preserved (>2700), got $speechMax", speechMax > 2700.0)
    }

    @Test
    fun `pure silence fails effective speech check`() {
        val fmt = AudioFormat(16000f, 16, 1, true, false)
        val silence = ByteArray(16000 * 2)
        val res = SpeechAudioPreprocessor.preprocessTo16kMono(silence, fmt)
        assertFalse(SpeechAudioPreprocessor.isEffectiveSpeech(res.pcmBytes, res.peak, res.activeSamples))
    }

    @Test
    fun `44_1kHz polyphase LUT resampling produces clean 16kHz speech output`() {
        val fmt = AudioFormat(44100f, 16, 1, true, false)
        val raw = pcm16Le(sinePcm(44100, 650.0, 0.5, 5000.0))
        val res = SpeechAudioPreprocessor.preprocessTo16kMono(raw, fmt)
        assertEquals("mono", res.channelMode)
        // 0.5s at 16 kHz = 8000 samples = 16000 bytes (± a few samples for integer rounding)
        assertTrue("Unexpected resampled size ${res.pcmBytes.size}", res.pcmBytes.size in 15980..16020)
        assertTrue(SpeechAudioPreprocessor.isEffectiveSpeech(res.pcmBytes, res.peak, res.activeSamples))
    }

    @Test
    fun `outer silence is trimmed while retaining speech margins`() {
        // 1s silence + 0.5s speech + 1s silence at 16 kHz = 40000 samples (80000 bytes)
        val totalSamples = 40000
        val samples = ShortArray(totalSamples)
        for (i in 16000 until 24000) {
            samples[i] = (4000.0 * sin(2.0 * PI * 700.0 * i / 16000.0)).toInt().toShort()
        }
        val fmt = AudioFormat(16000f, 16, 1, true, false)
        val res = SpeechAudioPreprocessor.preprocessTo16kMono(pcm16Le(samples), fmt)
        assertTrue("Expected trimmed output smaller than raw (${res.pcmBytes.size})", res.pcmBytes.size < 65000)
        assertTrue("Expected speech + margins preserved (${res.pcmBytes.size})", res.pcmBytes.size >= 16000)
    }
}
