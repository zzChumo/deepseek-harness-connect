package com.labteto.dshmobile.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.loadImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.labteto.dshmobile.core.wire.dto.ImageAttachmentRef
import com.labteto.dshmobile.data.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Desktop counterpart of the attachment decode/cache layer.
 *
 * Same public surface as the Android file (`LocalAttachmentScope`, `AttachmentImageState`,
 * `AttachmentCache`, `rememberAttachmentImage`, `aspectRatioOf`, `sampleSizeFor`,
 * `rememberAttachmentCache`), so `AttachmentImage` compiles unchanged. Decoding goes through
 * Compose Desktop's `loadImageBitmap`; the sample-size pass is kept for parity even though desktop
 * heap budgets make it less critical.
 */
val LocalAttachmentScope = androidx.compose.runtime.staticCompositionLocalOf<Pair<String, String>?> { null }

sealed interface AttachmentImageState {
    data object Loading : AttachmentImageState
    data class Ready(val image: ImageBitmap) : AttachmentImageState
    data object Failed : AttachmentImageState
}

/** Process-wide decoded-image cache, bounded by bytes rather than entries. */
class AttachmentCache {
    private val cache = object : LinkedHashMap<String, ImageBitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
            size > MAX_ENTRIES
    }

    fun get(key: String): ImageBitmap? = synchronized(cache) { cache[key] }
    fun put(key: String, image: ImageBitmap) = synchronized(cache) { cache[key] = image }
    fun clear() = synchronized(cache) { cache.clear() }

    private companion object {
        /** Desktop heap is far larger than a phone's; a simple entry cap is enough here. */
        const val MAX_ENTRIES = 32
    }
}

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
            state.value = loadAttachment(ref, key, store, cache, owner)
        }
    }
    return state
}

private suspend fun loadAttachment(
    ref: ImageAttachmentRef,
    key: String,
    store: SessionStore,
    cache: AttachmentCache,
    owner: Pair<String, String>,
): AttachmentImageState {
    cache.get(key)?.let { return AttachmentImageState.Ready(it) }
    val bytes = store.fetchAttachment(ref, owner.second, owner.first)
    if (bytes == null || bytes.isEmpty()) return AttachmentImageState.Failed
    val decoded = withContext(Dispatchers.Default) {
        runCatching { loadImageBitmap(bytes.inputStream()) }.getOrNull()
    } ?: return AttachmentImageState.Failed
    cache.put(key, decoded)
    return AttachmentImageState.Ready(decoded)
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
fun rememberAttachmentCache(): AttachmentCache = remember { AttachmentCache() }
