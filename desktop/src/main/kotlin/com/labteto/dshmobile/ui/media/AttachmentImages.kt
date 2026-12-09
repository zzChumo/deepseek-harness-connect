package com.labteto.dshmobile.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.res.loadImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.labteto.dshmobile.core.wire.dto.ImageAttachmentRef
import com.labteto.dshmobile.data.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

/**
 * Desktop counterpart of the attachment decode/cache layer.
 *
 * Same public surface as the Android file (`LocalAttachmentScope`, `AttachmentImageState`,
 * `AttachmentCache`, `rememberAttachmentImage`, `aspectRatioOf`, `sampleSizeFor`,
 * `rememberAttachmentCache`), so `AttachmentImage` compiles unchanged. Decoding downsamples via
 * Skia according to `sampleSizeFor`, and `AttachmentCache` is a process-wide byte-bounded LRU.
 */
val LocalAttachmentScope = androidx.compose.runtime.staticCompositionLocalOf<Pair<String, String>?> { null }

sealed interface AttachmentImageState {
    data object Loading : AttachmentImageState
    data class Ready(val image: ImageBitmap) : AttachmentImageState
    data object Failed : AttachmentImageState
}

/** Process-wide decoded-image LRU cache bounded by both decoded pixel bytes and entry count. */
class AttachmentCache(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val cache = LinkedHashMap<String, ImageBitmap>(16, 0.75f, true)
    private var currentBytes = 0L

    fun get(key: String): ImageBitmap? = synchronized(cache) { cache[key] }

    fun put(key: String, image: ImageBitmap) {
        val entryBytes = bitmapBytes(image)
        synchronized(cache) {
            cache.put(key, image)?.let { prev -> currentBytes -= bitmapBytes(prev) }
            currentBytes += entryBytes
            val iter = cache.entries.iterator()
            while ((cache.size > maxEntries || currentBytes > maxBytes) && cache.size > 1 && iter.hasNext()) {
                val eldest = iter.next()
                currentBytes -= bitmapBytes(eldest.value)
                iter.remove()
            }
        }
    }

    fun clear() = synchronized(cache) {
        cache.clear()
        currentBytes = 0L
    }

    internal val sizeBytes: Long get() = synchronized(cache) { currentBytes }
    internal val entryCount: Int get() = synchronized(cache) { cache.size }

    private companion object {
        const val DEFAULT_MAX_BYTES = 48L * 1024 * 1024
        const val DEFAULT_MAX_ENTRIES = 64

        fun bitmapBytes(image: ImageBitmap): Long =
            image.width.toLong().coerceAtLeast(1L) * image.height.toLong().coerceAtLeast(1L) * 4L
    }
}

private val sharedAttachmentCache = AttachmentCache()

@Composable
fun rememberAttachmentImage(
    ref: ImageAttachmentRef,
    targetWidthPx: Int,
    store: SessionStore,
    cache: AttachmentCache,
): State<AttachmentImageState> {
    val sample = remember(ref.width, targetWidthPx) { sampleSizeFor(ref.width, targetWidthPx) }
    val sessionId by store.currentSessionId.collectAsStateWithLifecycle()
    val owner = LocalAttachmentScope.current ?: (store.activeHostKey.orEmpty() to sessionId.orEmpty())
    val key = remember(owner, ref.attachmentId, sample) { "${owner.first}|${owner.second}|${ref.attachmentId}@$sample" }
    val state = remember(key) {
        mutableStateOf(cache.get(key)?.let(AttachmentImageState::Ready) ?: AttachmentImageState.Loading)
    }
    LaunchedEffect(key) {
        if (state.value is AttachmentImageState.Loading) {
            state.value = loadAttachment(ref, key, sample, store, cache, owner)
        }
    }
    return state
}

private suspend fun loadAttachment(
    ref: ImageAttachmentRef,
    key: String,
    sample: Int,
    store: SessionStore,
    cache: AttachmentCache,
    owner: Pair<String, String>,
): AttachmentImageState {
    cache.get(key)?.let { return AttachmentImageState.Ready(it) }
    val bytes = store.fetchAttachment(ref, owner.second, owner.first)
    if (bytes == null || bytes.isEmpty()) return AttachmentImageState.Failed
    val decoded = withContext(Dispatchers.Default) {
        decodeDownsampledBitmap(bytes, sample)
    } ?: return AttachmentImageState.Failed
    cache.put(key, decoded)
    return AttachmentImageState.Ready(decoded)
}

internal fun decodeDownsampledBitmap(bytes: ByteArray, sample: Int): ImageBitmap? {
    val factor = sample.coerceAtLeast(1)
    val skiaDecoded = runCatching {
        SkiaImage.makeFromEncoded(bytes).use { img ->
            val origW = img.width
            val origH = img.height
            if (origW <= 0 || origH <= 0) return@use null
            if (factor <= 1 || (origW <= 1 && origH <= 1)) {
                img.toComposeImageBitmap()
            } else {
                val targetW = (origW / factor).coerceAtLeast(1)
                val targetH = (origH / factor).coerceAtLeast(1)
                Surface.makeRasterN32Premul(targetW, targetH).use { surface ->
                    surface.canvas.drawImageRect(
                        img,
                        Rect.makeWH(origW.toFloat(), origH.toFloat()),
                        Rect.makeWH(targetW.toFloat(), targetH.toFloat()),
                        SamplingMode.LINEAR,
                        null,
                        true,
                    )
                    surface.makeImageSnapshot().use { snap -> snap.toComposeImageBitmap() }
                }
            }
        }
    }.getOrNull()
    if (skiaDecoded != null) return skiaDecoded
    return runCatching { loadImageBitmap(bytes.inputStream()) }.getOrNull()
}

fun aspectRatioOf(width: Int, height: Int): Float =
    if (width > 0 && height > 0) width.toFloat() / height.toFloat() else 1f

internal fun sampleSizeFor(intrinsicWidth: Int, targetWidthPx: Int): Int {
    if (intrinsicWidth <= 0 || targetWidthPx <= 0) return 1
    var sample = 1
    while (intrinsicWidth / (sample * 2) >= targetWidthPx) sample *= 2
    return sample
}

@Composable
fun rememberAttachmentCache(): AttachmentCache = sharedAttachmentCache
