package android.graphics

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.loadImageBitmap
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.Image as SkiaImage

/**
 * The slice of Android's bitmap API the chat composer uses to inspect a picked image: a bounds
 * pass to learn the intrinsic size and media type, then a decode for the thumbnail. Both go
 * through Compose Desktop's own decoder (Skia first so WebP/PNG/JPEG/GIF all work).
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
            val skiaOk = runCatching {
                SkiaImage.makeFromEncoded(bytes).use { skiaImg ->
                    opts.outWidth = skiaImg.width
                    opts.outHeight = skiaImg.height
                    true
                }
            }.getOrDefault(false)
            if (!skiaOk) {
                runCatching {
                    ImageIO.read(ByteArrayInputStream(bytes))?.let { image ->
                        opts.outWidth = image.width
                        opts.outHeight = image.height
                    }
                }
            }
        }
        if (opts?.inJustDecodeBounds == true) return null
        val image = runCatching { loadImageBitmap(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
        return Bitmap(image, image.width, image.height)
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
