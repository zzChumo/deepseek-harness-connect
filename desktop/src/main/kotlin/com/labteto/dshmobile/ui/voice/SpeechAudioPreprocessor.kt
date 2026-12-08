package com.labteto.dshmobile.ui.voice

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
 * 1. Stereo channel selection / phase-aware merge (prevents laptop dual-mic phase cancellation).
 * 2. Blackman-windowed sinc anti-aliasing decimation to 16 kHz (>60 dB stopband attenuation).
 * 3. 2nd-order Butterworth 85 Hz high-pass filter (removes DC offset, 50/60 Hz mains hum, fan rumble).
 * 4. Mic-open fade-in + leading/trailing silence trimming (with generous speech margins).
 * 5. Noise-aware speech-RMS normalization + smooth `tanh` soft-knee limiter.
 */
internal object SpeechAudioPreprocessor {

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

        // 2. Resample to 16 kHz with windowed-sinc anti-aliasing FIR filter.
        val mono16k = if (srcRate == 16000) monoSrc else resampleSincTo16k(monoSrc, srcRate)

        // 3. Remove residual DC offset and low-frequency rumble/hum (<85 Hz).
        applyHighPass85Hz(mono16k, 16000.0)

        // 4. Gentle 25 ms fade-in to suppress mic-open transient pop.
        val fadeSamples = minOf(400, mono16k.size)
        for (i in 0 until fadeSamples) {
            mono16k[i] *= (i.toDouble() / fadeSamples.toDouble())
        }

        // 5. Estimate noise floor and speech RMS across 20 ms frames, then trim long outer silence.
        val frameLen = 320 // 20 ms at 16 kHz
        val numFrames = mono16k.size / frameLen
        val frameRms = DoubleArray(numFrames)
        for (f in 0 until numFrames) {
            var sumSq = 0.0
            val base = f * frameLen
            for (k in 0 until frameLen) {
                val v = mono16k[base + k]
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
            var v = trimmed[i] * gain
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
    ): Pair<DoubleArray, String> {
        val frameSize = 2 * channels
        val ch0 = DoubleArray(frameCount)
        var mean0 = 0.0
        for (i in 0 until frameCount) {
            val idx0 = i * frameSize
            val s0 = ((rawBytes[idx0].toInt() and 0xFF) or (rawBytes[idx0 + 1].toInt() shl 8)).toShort().toDouble()
            ch0[i] = s0
            mean0 += s0
        }
        mean0 /= frameCount
        for (i in 0 until frameCount) ch0[i] -= mean0
        if (channels <= 1) return ch0 to "mono"

        val ch1 = DoubleArray(frameCount)
        var mean1 = 0.0
        for (i in 0 until frameCount) {
            val idx1 = i * frameSize + 2
            val s1 = ((rawBytes[idx1].toInt() and 0xFF) or (rawBytes[idx1 + 1].toInt() shl 8)).toShort().toDouble()
            ch1[i] = s1
            mean1 += s1
        }
        mean1 /= frameCount
        for (i in 0 until frameCount) ch1[i] -= mean1

        // High-pass copy for unbiased channel comparison (ignores DC/hum).
        val f0 = ch0.copyOf().also { applyHighPass85Hz(it, srcRate.toDouble()) }
        val f1 = ch1.copyOf().also { applyHighPass85Hz(it, srcRate.toDouble()) }
        var e0 = 0.0
        var e1 = 0.0
        var dot = 0.0
        for (i in 0 until frameCount) {
            e0 += f0[i] * f0[i]
            e1 += f1[i] * f1[i]
            dot += f0[i] * f1[i]
        }
        val rms0 = Math.sqrt(e0 / frameCount)
        val rms1 = Math.sqrt(e1 / frameCount)
        val corr = if (e0 > 1e-6 && e1 > 1e-6) dot / Math.sqrt(e0 * e1) else 0.0

        // Merge in-phase balanced stereo (+3 dB uncorrelated noise reduction); otherwise pick stronger channel.
        val ratio = if (rms0 > 1e-6 && rms1 > 1e-6) rms0 / rms1 else 0.0
        return if (corr > 0.25 && ratio in 0.35..2.85) {
            val merged = DoubleArray(frameCount) { i -> 0.5 * (ch0[i] + ch1[i]) }
            merged to "stereo-merge"
        } else if (rms1 > rms0) {
            ch1 to "stereo-ch1"
        } else {
            ch0 to "stereo-ch0"
        }
    }

    internal fun resampleSincTo16k(src: DoubleArray, srcRate: Int): DoubleArray {
        val dstCount = ((src.size.toLong() * 16000L) / srcRate).toInt().coerceAtLeast(1)
        val out = DoubleArray(dstCount)
        val ratio = srcRate.toDouble() / 16000.0
        if (ratio <= 1.0) {
            for (i in 0 until dstCount) {
                val pos = i * ratio
                val idx0 = pos.toInt().coerceIn(0, src.lastIndex)
                val idx1 = (idx0 + 1).coerceIn(0, src.lastIndex)
                val frac = pos - idx0
                out[i] = src[idx0] * (1.0 - frac) + src[idx1] * frac
            }
            return out
        }
        // Blackman-windowed sinc low-pass decimation (fc = 7200 Hz < 8000 Hz Nyquist, 33 taps).
        val cutoff = 7200.0 / srcRate.toDouble()
        val halfWidth = 16
        val twoPi = 2.0 * Math.PI
        for (i in 0 until dstCount) {
            val center = i * ratio
            val centerIdx = center.toInt()
            val start = (centerIdx - halfWidth).coerceAtLeast(0)
            val end = (centerIdx + halfWidth).coerceAtMost(src.lastIndex)
            var acc = 0.0
            var weightSum = 0.0
            for (j in start..end) {
                val dx = j - center
                val sinc = if (Math.abs(dx) < 1e-9) {
                    2.0 * cutoff
                } else {
                    Math.sin(twoPi * cutoff * dx) / (Math.PI * dx)
                }
                val u = (dx + halfWidth) / (2.0 * halfWidth)
                val window = if (u in 0.0..1.0) {
                    0.42 - 0.5 * Math.cos(twoPi * u) + 0.08 * Math.cos(2.0 * twoPi * u)
                } else {
                    0.0
                }
                val w = sinc * window
                acc += src[j] * w
                weightSum += w
            }
            out[i] = if (weightSum > 1e-9) acc / weightSum else 0.0
        }
        return out
    }

    /** 2nd-order Butterworth high-pass biquad at 85 Hz (strips DC offset, 50/60 Hz hum, fan rumble). */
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
        samples: DoubleArray,
        frameRms: DoubleArray,
        frameLen: Int,
        noiseRms: Double,
        speechRms: Double,
    ): DoubleArray {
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
