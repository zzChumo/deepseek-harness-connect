package com.labteto.dshmobile.ui.voice

import java.util.concurrent.ConcurrentHashMap
import javax.sound.sampled.AudioFormat

internal data class PreprocessedAudio(
    val pcmBytes: ByteArray,
    val peak: Int,
    val activeSamples: Int,
    val speechRms: Double,
    val noiseRms: Double,
    val gain: Double,
    val channelMode: String,
)

/**
 * Pure-JVM speech DSP front-end for desktop dictation.
 *
 * Pipeline:
 * 1. Stereo channel selection / phase-aware merge (in-place `FloatArray` + streaming high-pass
 *    correlation so peak heap stays ~5.5x lower than full-buffer `DoubleArray` copies).
 * 2. Precomputed Blackman-windowed sinc anti-aliasing decimation to 16 kHz (>60 dB stopband
 *    attenuation, using a constant 33-tap kernel for integer ratios like 48 kHz and a cached
 *    256-phase polyphase LUT for non-integer rates like 44.1 kHz — zero trig calls per sample).
 * 3. 2nd-order Butterworth 85 Hz high-pass filter (removes DC offset, 50/60 Hz mains hum, fan rumble).
 * 4. Mic-open fade-in + leading/trailing silence trimming (with generous speech margins).
 * 5. Noise-aware speech-RMS normalization + smooth `tanh` soft-knee limiter.
 */
internal object SpeechAudioPreprocessor {

    private const val SINC_HALF_WIDTH = 16
    private const val SINC_TAPS = SINC_HALF_WIDTH * 2 + 1
    private const val POLYPHASE_PHASES = 256

    private val integerKernelCache = ConcurrentHashMap<Int, FloatArray>()
    private val polyphaseKernelCache = ConcurrentHashMap<Int, Array<FloatArray>>()

    fun calculateRmsLevel(buffer: ByteArray, bytesRead: Int): Float {
        val evenBytes = bytesRead and 1.inv()
        val samples = evenBytes / 2
        if (samples <= 0) return 0f
        var mean = 0.0
        for (i in 0 until evenBytes step 2) {
            val sample = ((buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)).toShort().toDouble()
            mean += sample
        }
        mean /= samples
        var sum = 0.0
        for (i in 0 until evenBytes step 2) {
            val sample = ((buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)).toShort().toDouble() - mean
            sum += sample * sample
        }
        val rms = Math.sqrt(sum / samples)
        return (rms / 32768.0 * 3.5).coerceIn(0.0, 1.0).toFloat()
    }

    fun isEffectiveSpeech(pcmData: ByteArray, maxPeak: Int, activeSamples: Int): Boolean {
        // Minimum duration: at least 0.2 seconds (3200 samples * 2 bytes = 6400 bytes)
        if (pcmData.size < 6400) return false
        return maxPeak >= 80 && activeSamples >= 60
    }

    fun preprocessTo16kMono(rawBytes: ByteArray, srcFormat: AudioFormat): PreprocessedAudio {
        val channels = srcFormat.channels.coerceAtLeast(1)
        val srcRate = srcFormat.sampleRate.toInt().coerceAtLeast(8000)
        val frameSize = 2 * channels
        val frameCount = rawBytes.size / frameSize
        if (frameCount <= 0) {
            return PreprocessedAudio(ByteArray(0), 0, 0, 0.0, 0.0, 1.0, "empty")
        }

        // 1. Extract float mono signal with phase-aware stereo handling.
        val (monoSrc, channelMode) = extractCleanMono(rawBytes, frameCount, channels, srcRate)

        // 2. Resample to 16 kHz with precomputed windowed-sinc anti-aliasing FIR filter.
        val mono16k = if (srcRate == 16000) monoSrc else resampleSincTo16k(monoSrc, srcRate)

        // 3. Remove residual DC offset and low-frequency rumble/hum (<85 Hz).
        applyHighPass85Hz(mono16k, 16000.0)

        // 4. Gentle 25 ms fade-in to suppress mic-open transient pop.
        val fadeSamples = minOf(400, mono16k.size)
        for (i in 0 until fadeSamples) {
            mono16k[i] *= (i.toFloat() / fadeSamples.toFloat())
        }

        // 5. Estimate noise floor and speech RMS across 20 ms frames, then trim long outer silence.
        val frameLen = 320 // 20 ms at 16 kHz
        val numFrames = mono16k.size / frameLen
        val frameRms = DoubleArray(numFrames)
        for (f in 0 until numFrames) {
            var sumSq = 0.0
            val base = f * frameLen
            for (k in 0 until frameLen) {
                val v = mono16k[base + k].toDouble()
                sumSq += v * v
            }
            frameRms[f] = Math.sqrt(sumSq / frameLen)
        }

        val sortedRms = frameRms.sortedArray()
        val noiseRms = if (sortedRms.isNotEmpty()) sortedRms[(sortedRms.size * 15 / 100).coerceIn(0, sortedRms.lastIndex)] else 0.0
        val speechRms = if (sortedRms.isNotEmpty()) sortedRms[(sortedRms.size * 85 / 100).coerceIn(0, sortedRms.lastIndex)] else 0.0

        val trimmed = trimOuterSilence(mono16k, frameRms, frameLen, noiseRms, speechRms)

        // Measure pre-gain speech presence so pure silence isn't amplified into false speech.
        var rawPeak = 0
        var activeSamples = 0
        for (v in trimmed) {
            val abs = Math.abs(v).toInt()
            if (abs > rawPeak) rawPeak = abs
            if (abs > 60) activeSamples++
        }

        // 6. Noise-aware speech-RMS normalization with soft-knee limiter.
        val targetSpeechRms = 4200.0 // ~-18 dBFS, ideal operating range for SenseVoiceSmall
        val maxGainForNoise = if (noiseRms > 1.0) (650.0 / noiseRms).coerceAtLeast(1.0) else 6.0
        val desiredGain = if (speechRms > 40.0) (targetSpeechRms / speechRms) else 1.0
        val gain = desiredGain.coerceIn(1.0, minOf(6.0, maxGainForNoise))

        val out = ByteArray(trimmed.size * 2)
        val knee = 24000.0
        val headroom = 32767.0 - knee
        for (i in trimmed.indices) {
            var v = trimmed[i].toDouble() * gain
            val absV = Math.abs(v)
            if (absV > knee) {
                val excess = (absV - knee) / headroom
                val limited = knee + headroom * Math.tanh(excess)
                v = if (v >= 0.0) limited else -limited
            }
            val s = v.toInt().coerceIn(-32768, 32767)
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }

        return PreprocessedAudio(
            pcmBytes = out,
            peak = rawPeak,
            activeSamples = activeSamples,
            speechRms = speechRms,
            noiseRms = noiseRms,
            gain = gain,
            channelMode = channelMode,
        )
    }

    internal fun extractCleanMono(
        rawBytes: ByteArray,
        frameCount: Int,
        channels: Int,
        srcRate: Int,
    ): Pair<FloatArray, String> {
        val frameSize = 2 * channels
        val ch0 = FloatArray(frameCount)
        var mean0 = 0.0
        for (i in 0 until frameCount) {
            val idx0 = i * frameSize
            val s0 = ((rawBytes[idx0].toInt() and 0xFF) or (rawBytes[idx0 + 1].toInt() shl 8)).toShort().toFloat()
            ch0[i] = s0
            mean0 += s0
        }
        val m0 = (mean0 / frameCount).toFloat()
        for (i in 0 until frameCount) ch0[i] -= m0
        if (channels <= 1) return ch0 to "mono"

        val ch1 = FloatArray(frameCount)
        var mean1 = 0.0
        for (i in 0 until frameCount) {
            val idx1 = i * frameSize + 2
            val s1 = ((rawBytes[idx1].toInt() and 0xFF) or (rawBytes[idx1 + 1].toInt() shl 8)).toShort().toFloat()
            ch1[i] = s1
            mean1 += s1
        }
        val m1 = (mean1 / frameCount).toFloat()
        for (i in 0 until frameCount) ch1[i] -= m1

        // Streaming 85 Hz Butterworth high-pass for unbiased channel energy & correlation
        // without allocating full-length f0/f1 scratch arrays.
        val w0 = 2.0 * Math.PI * 85.0 / srcRate.toDouble()
        val cosW0 = Math.cos(w0)
        val alpha = Math.sin(w0) / (2.0 * 0.7071067811865476)
        val a0 = 1.0 + alpha
        val b0 = ((1.0 + cosW0) * 0.5) / a0
        val b1 = (-(1.0 + cosW0)) / a0
        val b2 = ((1.0 + cosW0) * 0.5) / a0
        val a1 = (-2.0 * cosW0) / a0
        val a2 = (1.0 - alpha) / a0

        var x0_1 = ch0[0].toDouble()
        var x0_2 = x0_1
        var y0_1 = 0.0
        var y0_2 = 0.0
        var x1_1 = ch1[0].toDouble()
        var x1_2 = x1_1
        var y1_1 = 0.0
        var y1_2 = 0.0

        var e0 = 0.0
        var e1 = 0.0
        var dot = 0.0
        for (i in 0 until frameCount) {
            val s0 = ch0[i].toDouble()
            val f0 = b0 * s0 + b1 * x0_1 + b2 * x0_2 - a1 * y0_1 - a2 * y0_2
            x0_2 = x0_1; x0_1 = s0; y0_2 = y0_1; y0_1 = f0

            val s1 = ch1[i].toDouble()
            val f1 = b0 * s1 + b1 * x1_1 + b2 * x1_2 - a1 * y1_1 - a2 * y1_2
            x1_2 = x1_1; x1_1 = s1; y1_2 = y1_1; y1_1 = f1

            e0 += f0 * f0
            e1 += f1 * f1
            dot += f0 * f1
        }
        val rms0 = Math.sqrt(e0 / frameCount)
        val rms1 = Math.sqrt(e1 / frameCount)
        val corr = if (e0 > 1e-6 && e1 > 1e-6) dot / Math.sqrt(e0 * e1) else 0.0

        // Merge in-phase balanced stereo in-place into ch0 (+3 dB SNR); otherwise pick stronger channel.
        val ratio = if (rms0 > 1e-6 && rms1 > 1e-6) rms0 / rms1 else 0.0
        return if (corr > 0.25 && ratio in 0.35..2.85) {
            for (i in 0 until frameCount) ch0[i] = 0.5f * (ch0[i] + ch1[i])
            ch0 to "stereo-merge"
        } else if (rms1 > rms0) {
            ch1 to "stereo-ch1"
        } else {
            ch0 to "stereo-ch0"
        }
    }

    internal fun resampleSincTo16k(src: FloatArray, srcRate: Int): FloatArray {
        val dstCount = ((src.size.toLong() * 16000L) / srcRate).toInt().coerceAtLeast(1)
        val out = FloatArray(dstCount)
        val ratio = srcRate.toDouble() / 16000.0
        if (ratio <= 1.0) {
            for (i in 0 until dstCount) {
                val pos = i * ratio
                val idx0 = pos.toInt().coerceIn(0, src.lastIndex)
                val idx1 = (idx0 + 1).coerceIn(0, src.lastIndex)
                val frac = (pos - idx0).toFloat()
                out[i] = src[idx0] * (1.0f - frac) + src[idx1] * frac
            }
            return out
        }

        // Fast exact integer decimation (e.g. 48 kHz -> 16 kHz = 3:1): constant 33-tap kernel.
        if (srcRate % 16000 == 0) {
            val step = srcRate / 16000
            val kernel = integerKernelCache.computeIfAbsent(srcRate) { buildSincKernel(it, frac = 0.0) }
            val lastSrc = src.lastIndex
            for (i in 0 until dstCount) {
                val center = i * step
                val start = center - SINC_HALF_WIDTH
                val end = center + SINC_HALF_WIDTH
                if (start >= 0 && end <= lastSrc) {
                    var acc = 0.0f
                    for (t in 0 until SINC_TAPS) {
                        acc += src[start + t] * kernel[t]
                    }
                    out[i] = acc
                } else {
                    val s = start.coerceAtLeast(0)
                    val e = end.coerceAtMost(lastSrc)
                    var acc = 0.0f
                    var wSum = 0.0f
                    for (j in s..e) {
                        val w = kernel[j - start]
                        acc += src[j] * w
                        wSum += w
                    }
                    out[i] = if (wSum > 1e-6f) acc / wSum else 0.0f
                }
            }
            return out
        }

        // Non-integer decimation (e.g. 44.1 kHz -> 16 kHz): cached 256-phase polyphase FIR LUT.
        val table = polyphaseKernelCache.computeIfAbsent(srcRate) { rate ->
            Array(POLYPHASE_PHASES) { phase ->
                buildSincKernel(rate, frac = phase.toDouble() / POLYPHASE_PHASES.toDouble())
            }
        }
        val lastSrc = src.lastIndex
        for (i in 0 until dstCount) {
            val center = i * ratio
            val centerIdx = center.toInt()
            val phase = ((center - centerIdx) * POLYPHASE_PHASES).toInt().coerceIn(0, POLYPHASE_PHASES - 1)
            val kernel = table[phase]
            val start = centerIdx - SINC_HALF_WIDTH
            val end = centerIdx + SINC_HALF_WIDTH
            if (start >= 0 && end <= lastSrc) {
                var acc = 0.0f
                for (t in 0 until SINC_TAPS) {
                    acc += src[start + t] * kernel[t]
                }
                out[i] = acc
            } else {
                val s = start.coerceAtLeast(0)
                val e = end.coerceAtMost(lastSrc)
                var acc = 0.0f
                var wSum = 0.0f
                for (j in s..e) {
                    val w = kernel[j - start]
                    acc += src[j] * w
                    wSum += w
                }
                out[i] = if (wSum > 1e-6f) acc / wSum else 0.0f
            }
        }
        return out
    }

    private fun buildSincKernel(srcRate: Int, frac: Double): FloatArray {
        val cutoff = 7200.0 / srcRate.toDouble()
        val twoPi = 2.0 * Math.PI
        val raw = DoubleArray(SINC_TAPS)
        var sum = 0.0
        for (t in 0 until SINC_TAPS) {
            val dx = (t - SINC_HALF_WIDTH) - frac
            val sinc = if (Math.abs(dx) < 1e-9) {
                2.0 * cutoff
            } else {
                Math.sin(twoPi * cutoff * dx) / (Math.PI * dx)
            }
            val u = (dx + SINC_HALF_WIDTH) / (2.0 * SINC_HALF_WIDTH)
            val window = if (u in 0.0..1.0) {
                0.42 - 0.5 * Math.cos(twoPi * u) + 0.08 * Math.cos(2.0 * twoPi * u)
            } else {
                0.0
            }
            val w = sinc * window
            raw[t] = w
            sum += w
        }
        val inv = if (sum > 1e-9) 1.0 / sum else 1.0
        return FloatArray(SINC_TAPS) { t -> (raw[t] * inv).toFloat() }
    }

    /** 2nd-order Butterworth high-pass biquad at 85 Hz (strips DC offset, 50/60 Hz hum, fan rumble). */
    internal fun applyHighPass85Hz(samples: FloatArray, sampleRate: Double) {
        if (samples.size < 4) return
        val w0 = 2.0 * Math.PI * 85.0 / sampleRate
        val cosW0 = Math.cos(w0)
        val alpha = Math.sin(w0) / (2.0 * 0.7071067811865476)
        val a0 = 1.0 + alpha
        val b0 = ((1.0 + cosW0) * 0.5) / a0
        val b1 = (-(1.0 + cosW0)) / a0
        val b2 = ((1.0 + cosW0) * 0.5) / a0
        val a1 = (-2.0 * cosW0) / a0
        val a2 = (1.0 - alpha) / a0

        var x1 = samples[0].toDouble()
        var x2 = x1
        var y1 = 0.0
        var y2 = 0.0
        for (i in samples.indices) {
            val x0 = samples[i].toDouble()
            val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            samples[i] = y0.toFloat()
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }
    }

    /** DoubleArray overload retained for high-precision filter unit tests. */
    internal fun applyHighPass85Hz(samples: DoubleArray, sampleRate: Double) {
        if (samples.size < 4) return
        val w0 = 2.0 * Math.PI * 85.0 / sampleRate
        val cosW0 = Math.cos(w0)
        val alpha = Math.sin(w0) / (2.0 * 0.7071067811865476)
        val a0 = 1.0 + alpha
        val b0 = ((1.0 + cosW0) * 0.5) / a0
        val b1 = (-(1.0 + cosW0)) / a0
        val b2 = ((1.0 + cosW0) * 0.5) / a0
        val a1 = (-2.0 * cosW0) / a0
        val a2 = (1.0 - alpha) / a0

        var x1 = samples[0]
        var x2 = samples[0]
        var y1 = 0.0
        var y2 = 0.0
        for (i in samples.indices) {
            val x0 = samples[i]
            val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            samples[i] = y0
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }
    }

    internal fun trimOuterSilence(
        samples: FloatArray,
        frameRms: DoubleArray,
        frameLen: Int,
        noiseRms: Double,
        speechRms: Double,
    ): FloatArray {
        if (frameRms.size < 20 || speechRms < 60.0) return samples
        val threshold = maxOf(noiseRms * 2.2, speechRms * 0.12, 55.0)
        var firstActive = -1
        var lastActive = -1
        for (i in frameRms.indices) {
            if (frameRms[i] >= threshold) {
                if (firstActive < 0) firstActive = i
                lastActive = i
            }
        }
        if (firstActive < 0 || lastActive < firstActive) return samples
        // Keep generous 260 ms lead-in (13 frames) and 300 ms tail (15 frames) for SenseVoice context.
        val startFrame = (firstActive - 13).coerceAtLeast(0)
        val endFrame = (lastActive + 16).coerceAtMost(frameRms.size)
        val startSample = (startFrame * frameLen).coerceIn(0, samples.size)
        val endSample = (endFrame * frameLen).coerceIn(startSample, samples.size)
        if (endSample - startSample < 3200) return samples
        return samples.copyOfRange(startSample, endSample)
    }
}
