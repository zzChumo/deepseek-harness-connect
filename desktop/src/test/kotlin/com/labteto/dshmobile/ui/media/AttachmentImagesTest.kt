package com.labteto.dshmobile.ui.media

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import com.labteto.dshmobile.ui.screens.main.preview.computeAnimatedMaxEdge
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentImagesTest {

    private fun samplePng(width: Int, height: Int): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.color = Color(0x33, 0x66, 0x99, 0xFF)
            g.fillRect(0, 0, width, height)
        } finally {
            g.dispose()
        }
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "png", out)
        return out.toByteArray()
    }

    @Test
    fun `AttachmentCache evicts LRU entries once byte budget is exceeded`() {
        // Each 100x100 bitmap = 40,000 bytes. Budget of 90,000 bytes fits 2 entries.
        val cache = AttachmentCache(maxBytes = 90_000L, maxEntries = 10)
        val a = ImageBitmap(100, 100)
        val b = ImageBitmap(100, 100)
        val c = ImageBitmap(100, 100)

        cache.put("a", a)
        cache.put("b", b)
        assertEquals(2, cache.entryCount)
        assertEquals(80_000L, cache.sizeBytes)

        // Touch "a" so "b" becomes eldest
        assertNotNull(cache.get("a"))
        cache.put("c", c)

        assertEquals(2, cache.entryCount)
        assertEquals(80_000L, cache.sizeBytes)
        assertNotNull(cache.get("a"))
        assertNull(cache.get("b"))
        assertNotNull(cache.get("c"))
    }

    @Test
    fun `decodeDownsampledBitmap scales down according to sample factor`() {
        val png = samplePng(400, 200)
        val full = decodeDownsampledBitmap(png, sample = 1)
        assertNotNull(full)
        assertEquals(400, full!!.width)
        assertEquals(200, full.height)

        val quarter = decodeDownsampledBitmap(png, sample = 4)
        assertNotNull(quarter)
        assertEquals(100, quarter!!.width)
        assertEquals(50, quarter.height)
    }

    @Test
    fun `BitmapFactory respects inJustDecodeBounds and inSampleSize`() {
        val png = samplePng(800, 400)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        assertNull(BitmapFactory.decodeByteArray(png, 0, png.size, bounds))
        assertEquals(800, bounds.outWidth)
        assertEquals(400, bounds.outHeight)
        assertEquals("image/png", bounds.outMimeType)

        val thumbOpts = BitmapFactory.Options().apply { inSampleSize = 4 }
        val thumb = BitmapFactory.decodeByteArray(png, 0, png.size, thumbOpts)
        assertNotNull(thumb)
        assertEquals(200, thumb!!.width)
        assertEquals(100, thumb.height)
    }

    @Test
    fun `computeAnimatedMaxEdge clamps high-frame-count HD animations within byte budget`() {
        // 120 frames of 1920x1080 RGBA would be ~995 MB without clamping.
        val clamped = computeAnimatedMaxEdge(1920, 1080, frameCount = 120, requestedMaxEdge = 2048)
        assertTrue("Expected clamped maxEdge < 500, got $clamped", clamped in 64..500)

        // Small 10-frame 320x240 animation stays untouched.
        val small = computeAnimatedMaxEdge(320, 240, frameCount = 10, requestedMaxEdge = 2048)
        assertEquals(320, small)
    }
}
