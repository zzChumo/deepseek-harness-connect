package com.labteto.dshmobile.ui.voice

import com.labteto.dshmobile.desktop.DesktopRuntime
import com.sun.jna.Platform
import java.io.File
import java.io.FileOutputStream
import javax.sound.sampled.AudioFormat

/**
 * Manages temporary dictation WAV files: RIFF/PCM writing, ASCII-safe Windows path selection,
 * retry deletion after process exit, and orphan cleanup.
 */
internal object WavFileStore {

    private const val STALE_WAV_AGE_MS = 5L * 60L * 1000L

    fun selectTempWavFile(): File {
        val fileName = "dsh-dictation-${System.currentTimeMillis()}.wav"
        if (!Platform.isWindows()) {
            return File(DesktopRuntime.cacheDir, fileName)
        }
        val candidates = buildList {
            add(DesktopRuntime.cacheDir)
            System.getProperty("java.io.tmpdir")?.takeIf { it.isNotBlank() }?.let(::File)?.let(::add)
            add(File("C:\\Windows\\Temp"))
        }
        for (dir in candidates) {
            val path = dir.absolutePath
            if (path.all { it.code < 128 } && (dir.isDirectory || dir.mkdirs()) && dir.canWrite()) {
                return File(dir, fileName)
            }
        }
        return File(DesktopRuntime.cacheDir, fileName)
    }

    fun deleteWavReliably(wavFile: File) {
        repeat(5) { attempt ->
            if (!wavFile.exists()) return
            if (runCatching { wavFile.delete() }.getOrDefault(false)) return
            if (attempt < 4) runCatching { Thread.sleep(50L) }
        }
    }

    fun sweepStaleWavFiles(
        dirs: List<File> = defaultSweepDirs(),
        cutoffMs: Long = System.currentTimeMillis() - STALE_WAV_AGE_MS,
    ) {
        val uniqueDirs = dirs.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        for (dir in uniqueDirs) {
            if (!dir.isDirectory) continue
            val files = runCatching {
                dir.listFiles { f ->
                    f.isFile &&
                        f.name.endsWith(".wav") &&
                        (f.name.startsWith("dsh-dictation-") || f.name.startsWith("dictation-"))
                }
            }.getOrNull() ?: continue
            for (f in files) {
                if (f.lastModified() < cutoffMs) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    private fun defaultSweepDirs(): List<File> = buildList {
        add(DesktopRuntime.cacheDir)
        if (Platform.isWindows()) {
            System.getProperty("java.io.tmpdir")?.takeIf { it.isNotBlank() }?.let(::File)?.let(::add)
            add(File("C:\\Windows\\Temp"))
        }
    }

    fun writeWavFile(file: File, pcmData: ByteArray, format: AudioFormat) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            val totalAudioLen = pcmData.size.toLong()
            val totalDataLen = totalAudioLen + 36
            val longSampleRate = format.sampleRate.toLong()
            val channels = format.channels
            val byteRate = (format.sampleRate * channels * format.sampleSizeInBits / 8).toLong()

            val header = ByteArray(44)
            header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
            header[4] = (totalDataLen and 0xffL).toByte(); header[5] = (totalDataLen shr 8 and 0xffL).toByte()
            header[6] = (totalDataLen shr 16 and 0xffL).toByte(); header[7] = (totalDataLen shr 24 and 0xffL).toByte()
            header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
            header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
            header[16] = 16; header[17] = 0; header[18] = 0; header[19] = 0 // PCM chunk size
            header[20] = 1; header[21] = 0 // PCM format
            header[22] = channels.toByte(); header[23] = 0
            header[24] = (longSampleRate and 0xffL).toByte(); header[25] = (longSampleRate shr 8 and 0xffL).toByte()
            header[26] = (longSampleRate shr 16 and 0xffL).toByte(); header[27] = (longSampleRate shr 24 and 0xffL).toByte()
            header[28] = (byteRate and 0xffL).toByte(); header[29] = (byteRate shr 8 and 0xffL).toByte()
            header[30] = (byteRate shr 16 and 0xffL).toByte(); header[31] = (byteRate shr 24 and 0xffL).toByte()
            header[32] = (channels * 2).toByte(); header[33] = 0 // block align
            header[34] = 16; header[35] = 0 // bits per sample
            header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
            header[40] = (totalAudioLen and 0xffL).toByte(); header[41] = (totalAudioLen shr 8 and 0xffL).toByte()
            header[42] = (totalAudioLen shr 16 and 0xffL).toByte(); header[43] = (totalAudioLen shr 24 and 0xffL).toByte()
            out.write(header, 0, 44)
            out.write(pcmData)
        }
    }
}
