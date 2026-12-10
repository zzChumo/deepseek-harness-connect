package android.graphics

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.res.loadImageBitmap
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

/**
 * The slice of Android's bitmap API the chat composer uses to inspect a picked image: a bounds
 * pass to learn the intrinsic size and media type, then a downsampled decode for the thumbnail.
 * Both go through Skia in a single pass and respect `Options.inSampleSize` so 56dp thumbnails do
 * not retain full-resolution 4K bitmaps in native memory.
 */
class Bitmap internal constructor(val image: ImageBitmap, val width: Int, val height: Int) {
    enum class Config { ARGB_8888 }
}

object BitmapFactory {
    class Options {
        var inJustDecodeBounds: Boolean = false
        var inSampleSize: Int = 1
        var outWidth: Int = -1
        var outHeight: Int = -1
        var outMimeType: String? = null
    }

    fun decodeByteArray(data: ByteArray, offset: Int, length: Int, opts: Options?): Bitmap? {
        val bytes = if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length)
        if (opts != null) {
            opts.outMimeType = sniffMime(bytes)
        }
        val boundsOnly = opts?.inJustDecodeBounds == true
        val sample = (opts?.inSampleSize ?: 1).coerceAtLeast(1)

        var skiaDecoded = false
        val skiaBitmap: Bitmap? = runCatching {
            SkiaImage.makeFromEncoded(bytes).use { skiaImg ->
                val origW = skiaImg.width
                val origH = skiaImg.height
                if (origW <= 0 || origH <= 0) return@use null
                skiaDecoded = true
                if (opts != null) {
                    opts.outWidth = origW
                    opts.outHeight = origH
                }
                if (boundsOnly) return@use null
                val composeBitmap = if (sample <= 1 || (origW <= 1 && origH <= 1)) {
                    skiaImg.toComposeImageBitmap()
                } else {
                    val targetW = (origW / sample).coerceAtLeast(1)
                    val targetH = (origH / sample).coerceAtLeast(1)
                    Surface.makeRasterN32Premul(targetW, targetH).use { surface ->
                        surface.canvas.drawImageRect(
                            skiaImg,
                            Rect.makeWH(origW.toFloat(), origH.toFloat()),
                            Rect.makeWH(targetW.toFloat(), targetH.toFloat()),
                            SamplingMode.LINEAR,
                            null,
                            true,
                        )
                        surface.makeImageSnapshot().use { snap -> snap.toComposeImageBitmap() }
                    }
                }
                Bitmap(composeBitmap, composeBitmap.width, composeBitmap.height)
            }
        }.getOrNull()

        if (boundsOnly) {
            if (!skiaDecoded && opts != null) {
                probeBoundsWithImageIo(bytes, opts)
            }
            return null
        }
        if (skiaBitmap != null) return skiaBitmap

        // Fallback if Skia could not decode this format.
        val image = runCatching { loadImageBitmap(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
        if (opts != null && opts.outWidth < 0) {
            opts.outWidth = image.width
            opts.outHeight = image.height
        }
        return Bitmap(image, image.width, image.height)
    }

    private fun probeBoundsWithImageIo(bytes: ByteArray, opts: Options) {
        runCatching {
            ImageIO.createImageInputStream(ByteArrayInputStream(bytes))?.use { stream ->
                val readers = ImageIO.getImageReaders(stream)
                if (readers.hasNext()) {
                    val reader = readers.next()
                    try {
                        reader.input = stream
                        opts.outWidth = reader.getWidth(0)
                        opts.outHeight = reader.getHeight(0)
                    } finally {
                        reader.dispose()
                    }
                }
            }
        }
    }

    /** Enough sniffing for the composer's "what did the user pick" check. */
    private fun sniffMime(bytes: ByteArray): String? {
        fun startsWith(vararg prefix: Int): Boolean =
            bytes.size >= prefix.size && prefix.indices.all { bytes[it] == prefix[it].toByte() }
        fun matchesAt(offset: Int, vararg pattern: Int): Boolean =
            bytes.size >= offset + pattern.size && pattern.indices.all { bytes[offset + it] == pattern[it].toByte() }
        return when {
            startsWith(0xFF, 0xD8, 0xFF) -> "image/jpeg"
            startsWith(0x89, 0x50, 0x4E, 0x47) -> "image/png"
            startsWith(0x47, 0x49, 0x46) -> "image/gif"
            startsWith(0x52, 0x49, 0x46, 0x46) && matchesAt(8, 0x57, 0x45, 0x42, 0x50) -> "image/webp"
            startsWith(0x42, 0x4D) -> "image/bmp"
            else -> null
        }
    }
}
