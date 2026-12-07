package com.labteto.dshmobile.ui.screens.main.preview

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import com.labteto.dshmobile.R
import com.labteto.dshmobile.ui.components.DsHaptics
import com.labteto.dshmobile.ui.components.FeatherIcons
import com.labteto.dshmobile.ui.components.HapticTicker
import com.labteto.dshmobile.ui.components.clickable
import com.labteto.dshmobile.ui.components.rememberDsHaptics
import com.labteto.dshmobile.ui.theme.DsAnimations
import com.labteto.dshmobile.ui.theme.DsSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedOrigin
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_ANIMATED_FRAMES = 120

internal class AnimatedFrame(
    val bitmap: ImageBitmap,
    val durationMs: Int,
)

/** A picture the desktop Skia/ImageIO decoder managed to decode. */
internal sealed interface DecodedImage {
    val originalWidth: Int
    val originalHeight: Int

    class Still(
        val bitmap: ImageBitmap,
        override val originalWidth: Int,
        override val originalHeight: Int,
    ) : DecodedImage

    class Animated(
        val frames: List<AnimatedFrame>,
        override val originalWidth: Int,
        override val originalHeight: Int,
    ) : DecodedImage
}

/**
 * Decodes [bytes] using Skia (with ImageIO fallback), downsampling if the longest edge exceeds
 * [maxEdge]. Supports still images (PNG, JPEG, WebP, GIF, BMP, ICO) and animated GIF/WebP.
 */
internal fun decodeImage(bytes: ByteArray, maxEdge: Int): DecodedImage? {
    decodeAnimatedWithSkia(bytes, maxEdge)?.let { return it }
    decodeStillWithSkia(bytes, maxEdge)?.let { return it }
    return decodeWithImageIo(bytes, maxEdge)
}

private fun decodeAnimatedWithSkia(bytes: ByteArray, maxEdge: Int): DecodedImage.Animated? = try {
    Data.makeFromBytes(bytes).use { data ->
        Codec.makeFromData(data).use { codec ->
            val count = codec.frameCount
            if (count <= 1) return null
            val origW = codec.width
            val origH = codec.height
            if (origW <= 0 || origH <= 0) return null
            val frameLimit = minOf(count, MAX_ANIMATED_FRAMES)
            val infos = codec.framesInfo
            val frames = ArrayList<AnimatedFrame>(frameLimit)
            val decodedBitmaps = arrayOfNulls<Bitmap>(frameLimit)
            try {
                for (i in 0 until frameLimit) {
                    val info = infos.getOrNull(i)
                    val required = info?.requiredFrame ?: -1
                    val bmp = Bitmap()
                    bmp.allocPixels(codec.imageInfo)
                    if (required in 0 until i && decodedBitmaps[required] != null) {
                        val prior = decodedBitmaps[required]!!
                        val pixels = prior.readPixels(codec.imageInfo, codec.imageInfo.minRowBytes, 0, 0)
                        if (pixels != null) {
                            bmp.installPixels(codec.imageInfo, pixels, codec.imageInfo.minRowBytes)
                        }
                        codec.readPixels(bmp, i, required)
                    } else {
                        bmp.erase(0)
                        codec.readPixels(bmp, i)
                    }
                    decodedBitmaps[i] = bmp
                    Image.makeFromBitmap(bmp).use { frameImg ->
                        val scaled = scaleDownIfNeeded(frameImg, origW, origH, maxEdge)
                        try {
                            val duration = info?.duration?.takeIf { it > 0 } ?: 100
                            frames.add(AnimatedFrame(scaled.toComposeImageBitmap(), duration))
                        } finally {
                            if (scaled !== frameImg) scaled.close()
                        }
                    }
                }
            } finally {
                decodedBitmaps.forEach { it?.close() }
            }
            if (frames.size <= 1) null else DecodedImage.Animated(frames, origW, origH)
        }
    }
} catch (_: Throwable) {
    null
}

private fun decodeStillWithSkia(bytes: ByteArray, maxEdge: Int): DecodedImage.Still? = try {
    Data.makeFromBytes(bytes).use { data ->
        val origin = runCatching {
            Codec.makeFromData(data).use { it.encodedOrigin }
        }.getOrDefault(EncodedOrigin.TOP_LEFT)
        Image.makeFromEncoded(bytes).use { rawImg ->
            val oriented = applyOrigin(rawImg, origin)
            try {
                val origW = oriented.width
                val origH = oriented.height
                if (origW <= 0 || origH <= 0) return null
                val scaled = scaleDownIfNeeded(oriented, origW, origH, maxEdge)
                try {
                    DecodedImage.Still(scaled.toComposeImageBitmap(), origW, origH)
                } finally {
                    if (scaled !== oriented) scaled.close()
                }
            } finally {
                if (oriented !== rawImg) oriented.close()
            }
        }
    }
} catch (_: Throwable) {
    null
}

private fun applyOrigin(img: Image, origin: EncodedOrigin): Image {
    if (origin == EncodedOrigin.TOP_LEFT) return img
    val w = img.width
    val h = img.height
    val swapped = origin == EncodedOrigin.LEFT_TOP ||
        origin == EncodedOrigin.RIGHT_TOP ||
        origin == EncodedOrigin.RIGHT_BOTTOM ||
        origin == EncodedOrigin.LEFT_BOTTOM
    val outW = if (swapped) h else w
    val outH = if (swapped) w else h
    return try {
        Surface.makeRasterN32Premul(outW, outH).use { surface ->
            val canvas = surface.canvas
            when (origin) {
                EncodedOrigin.TOP_RIGHT -> {
                    canvas.translate(outW.toFloat(), 0f)
                    canvas.scale(-1f, 1f)
                }
                EncodedOrigin.BOTTOM_RIGHT -> {
                    canvas.translate(outW.toFloat(), outH.toFloat())
                    canvas.rotate(180f)
                }
                EncodedOrigin.BOTTOM_LEFT -> {
                    canvas.translate(0f, outH.toFloat())
                    canvas.scale(1f, -1f)
                }
                EncodedOrigin.LEFT_TOP -> {
                    canvas.rotate(90f)
                    canvas.scale(1f, -1f)
                }
                EncodedOrigin.RIGHT_TOP -> {
                    canvas.translate(outW.toFloat(), 0f)
                    canvas.rotate(90f)
                }
                EncodedOrigin.RIGHT_BOTTOM -> {
                    canvas.translate(outW.toFloat(), outH.toFloat())
                    canvas.rotate(270f)
                    canvas.scale(1f, -1f)
                }
                EncodedOrigin.LEFT_BOTTOM -> {
                    canvas.translate(0f, outH.toFloat())
                    canvas.rotate(270f)
                }
                else -> Unit
            }
            canvas.drawImage(img, 0f, 0f)
            surface.makeImageSnapshot()
        }
    } catch (_: Throwable) {
        img
    }
}

private fun decodeWithImageIo(bytes: ByteArray, maxEdge: Int): DecodedImage.Still? = try {
    val buffered = ImageIO.read(ByteArrayInputStream(bytes)) ?: return null
    val origW = buffered.width
    val origH = buffered.height
    if (origW <= 0 || origH <= 0) return null
    val largest = max(origW, origH)
    val finalImage = if (maxEdge > 0 && largest > maxEdge) {
        val scale = maxEdge.toDouble() / largest.toDouble()
        val targetW = (origW * scale).roundToInt().coerceAtLeast(1)
        val targetH = (origH * scale).roundToInt().coerceAtLeast(1)
        BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB).also { out ->
            val g = out.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.drawImage(buffered, 0, 0, targetW, targetH, null)
            } finally {
                g.dispose()
            }
        }
    } else {
        buffered
    }
    DecodedImage.Still(finalImage.toComposeImageBitmap(), origW, origH)
} catch (_: Throwable) {
    null
}

private fun scaleDownIfNeeded(img: Image, origW: Int, origH: Int, maxEdge: Int): Image {
    val largest = max(origW, origH)
    if (maxEdge <= 0 || largest <= maxEdge) return img
    val scale = maxEdge.toFloat() / largest.toFloat()
    val targetW = (origW * scale).roundToInt().coerceAtLeast(1)
    val targetH = (origH * scale).roundToInt().coerceAtLeast(1)
    return try {
        Surface.makeRasterN32Premul(targetW, targetH).use { surface ->
            surface.canvas.drawImageRect(
                img,
                Rect.makeWH(origW.toFloat(), origH.toFloat()),
                Rect.makeWH(targetW.toFloat(), targetH.toFloat()),
                SamplingMode.LINEAR,
                null,
                true,
            )
            surface.makeImageSnapshot()
        }
    } catch (_: Throwable) {
        img
    }
}

/**
 * Pinch, pan and double-tap state for one picture. All positions are measured from the centre of
 * the viewport; see [ZoomMath] for the arithmetic.
 */
@Stable
internal class ZoomState(private val maxScale: Float = 8f) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    /** Cover the viewport instead of fitting inside it. */
    var fill by mutableStateOf(false)
        private set
    var viewport by mutableStateOf(IntSize.Zero)
    var picture by mutableStateOf(IntSize.Zero)

    var haptics: DsHaptics? = null
        set(value) {
            if (field !== value) ticker = value?.ticker()
            field = value
        }
    private var ticker: HapticTicker? = null

    private fun center() = Offset(viewport.width / 2f, viewport.height / 2f)

    private fun clamp(candidate: Offset, atScale: Float): Offset {
        val (baseW, baseH) = ZoomMath.baseSize(
            viewport.width.toFloat(), viewport.height.toFloat(), picture.width.toFloat(), picture.height.toFloat(), fill,
        )
        return Offset(
            ZoomMath.clampPan(candidate.x, ZoomMath.maxPan(viewport.width.toFloat(), baseW, atScale)),
            ZoomMath.clampPan(candidate.y, ZoomMath.maxPan(viewport.height.toFloat(), baseH, atScale)),
        )
    }

    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val focus = centroid - center()
        val next = ZoomMath.clampScale(scale * zoom, 1f, maxScale)
        val moved = Offset(
            ZoomMath.zoomAbout(offset.x, focus.x, scale, next),
            ZoomMath.zoomAbout(offset.y, focus.y, scale, next),
        ) + pan
        val before = scale
        scale = next
        offset = if (next <= 1f) Offset.Zero else clamp(moved, next)
        if ((before > 1f && next <= 1f) || (before < maxScale && next >= maxScale)) ticker?.settle()
    }

    suspend fun zoomTo(target: Float, at: Offset? = null) {
        val next = ZoomMath.clampScale(target, 1f, maxScale)
        val focus = (at ?: center()) - center()
        val goal = if (next <= 1f) {
            Offset.Zero
        } else {
            clamp(
                Offset(
                    ZoomMath.zoomAbout(offset.x, focus.x, scale, next),
                    ZoomMath.zoomAbout(offset.y, focus.y, scale, next),
                ),
                next,
            )
        }
        val fromScale = scale
        val fromOffset = offset
        animate(0f, 1f, animationSpec = tween(220, easing = DsAnimations.inkDecelerate)) { t, _ ->
            scale = fromScale + (next - fromScale) * t
            offset = Offset(fromOffset.x + (goal.x - fromOffset.x) * t, fromOffset.y + (goal.y - fromOffset.y) * t)
        }
    }

    suspend fun doubleTap(at: Offset) {
        zoomTo(nextZoomStep(scale, maxScale), at)
        ticker?.settle()
    }

    suspend fun zoomBy(factor: Float) {
        zoomTo(scale * factor)
        if (scale <= 1f || scale >= maxScale) ticker?.settle()
    }

    fun toggleFill() {
        fill = !fill
        scale = 1f
        offset = Offset.Zero
    }
}

@Composable
internal fun ImageStage(
    bytes: ByteArray,
    maxEdge: Int,
    actions: PreviewActions,
    modifier: Modifier = Modifier,
    zoom: ZoomState? = null,
    onDecoded: (DecodedImage) -> Unit = {},
) {
    var decoded by remember(bytes) { mutableStateOf<DecodedImage?>(null) }
    var failed by remember(bytes) { mutableStateOf(false) }
    LaunchedEffect(bytes) {
        val result = withContext(Dispatchers.Default) { decodeImage(bytes, maxEdge) }
        if (result == null) {
            failed = true
        } else {
            decoded = result
            zoom?.picture = IntSize(result.originalWidth, result.originalHeight)
            onDecoded(result)
        }
    }
    val picture = decoded
    val haptics = rememberDsHaptics()
    SideEffect { zoom?.haptics = haptics }
    when {
        failed -> NoticeCard(
            icon = FeatherIcons.Image,
            title = stringResource(R.string.preview_cant_show_title),
            body = stringResource(R.string.preview_image_unsupported),
            modifier = modifier,
            action = { SaveCopyButton(actions) },
        )
        picture == null -> ImageSkeleton(modifier)
        else -> {
            val scope = rememberCoroutineScope()
            val gestures = if (zoom == null) {
                if (actions.onOpenFull != null) Modifier.clickable(onClick = actions.onOpenFull) else Modifier
            } else {
                Modifier
                    .onSizeChanged { zoom.viewport = it }
                    .pointerInput(zoom) {
                        detectTapGestures(onDoubleTap = { at -> scope.launch { zoom.doubleTap(at) } })
                    }
                    .pointerInput(zoom) {
                        detectTransformGestures { centroid, pan, gestureZoom, _ -> zoom.transform(centroid, pan, gestureZoom) }
                    }
            }
            PreviewFrame(modifier, framed = zoom == null) {
                val layer = if (zoom == null) {
                    Modifier
                } else {
                    Modifier.graphicsLayer {
                        scaleX = zoom.scale
                        scaleY = zoom.scale
                        translationX = zoom.offset.x
                        translationY = zoom.offset.y
                    }
                }
                val fill = zoom?.fill == true
                Box(Modifier.fillMaxSize().then(gestures).clipToBounds(), contentAlignment = Alignment.Center) {
                    when (picture) {
                        is DecodedImage.Still -> Image(
                            picture.bitmap,
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(layer)
                                .then(if (zoom == null) Modifier.padding(DsSpacing.small) else Modifier),
                            contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
                        )
                        is DecodedImage.Animated -> AnimatedPicture(
                            frames = picture.frames,
                            fill = fill,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(layer)
                                .then(if (zoom == null) Modifier.padding(DsSpacing.small) else Modifier),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimatedPicture(frames: List<AnimatedFrame>, fill: Boolean, modifier: Modifier) {
    var index by remember(frames) { mutableIntStateOf(0) }
    LaunchedEffect(frames) {
        if (frames.size <= 1) return@LaunchedEffect
        while (isActive) {
            val frame = frames[index]
            delay(frame.durationMs.toLong().coerceAtLeast(16L))
            index = (index + 1) % frames.size
        }
    }
    Image(
        bitmap = frames[index].bitmap,
        contentDescription = null,
        modifier = modifier,
        contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
    )
}
