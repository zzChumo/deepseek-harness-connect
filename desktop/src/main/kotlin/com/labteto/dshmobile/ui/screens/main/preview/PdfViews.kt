/**
 * Desktop Fork Delta vs upstream `app/.../ui/screens/main/preview/PdfViews.kt`:
 * - Uses Apache PDFBox (`PDDocument` + `PDFRenderer`) instead of Android `PdfRenderer` + `ParcelFileDescriptor`.
 * - Converts `BufferedImage` to Compose `ImageBitmap` via Skiko and clamps pixel count (`MAX_PAGE_PIXELS`)
 *   to prevent OOM on ultra-tall pages.
 */
package com.labteto.dshmobile.ui.screens.main.preview

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.R
import com.labteto.dshmobile.ui.components.HapticTicker
import com.labteto.dshmobile.ui.components.rememberHapticTicker
import com.labteto.dshmobile.ui.components.skeleton
import com.labteto.dshmobile.ui.screens.main.PreviewTab
import com.labteto.dshmobile.ui.theme.DsShapes
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val MAX_ZOOM = 4f
private const val MAX_PAGE_PX = 2800
private const val MAX_PAGE_PIXELS = 12_000_000L
private const val MAX_SIZED_PAGES = 1000
private const val MAX_CACHE_ENTRIES = 16
private const val MAX_CACHE_BYTES = 48L * 1024 * 1024

private val pdfCloseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * Desktop PDF session backed by Apache PDFBox. Renders pages on [Dispatchers.IO] behind [lock]
 * and keeps a bounded LRU cache of recent [ImageBitmap]s.
 */
internal class PdfSession private constructor(
    private val document: PDDocument,
    val aspects: List<Float>,
) {
    val pageCount: Int = document.numberOfPages
    private val renderer = PDFRenderer(document)
    private val lock = Mutex()
    @Volatile
    private var closing = false
    private var closed = false
    private var cacheBytes = 0L
    private val cache = LinkedHashMap<String, ImageBitmap>(MAX_CACHE_ENTRIES, 0.75f, true)

    suspend fun render(index: Int, widthPx: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        if (closing) return@withContext null
        lock.withLock {
            if (closed || closing || index !in 0 until pageCount) return@withLock null
            val key = "$index@$widthPx"
            cache[key]?.let { return@withLock it }
            try {
                val page = document.getPage(index)
                val box = page.cropBox ?: page.mediaBox
                val rotated = (page.rotation % 180) != 0
                val ptsWidth = (if (rotated) box.height else box.width).coerceAtLeast(1f)
                val ptsHeight = (if (rotated) box.width else box.height).coerceAtLeast(1f)
                val targetPx = widthPx.coerceIn(1, MAX_PAGE_PX)
                val widthDpi = (targetPx / ptsWidth) * 72f
                // Clamp total pixel count to MAX_PAGE_PIXELS so tall receipts/diagrams cannot OOM.
                val maxPixelDpi = sqrt(MAX_PAGE_PIXELS.toDouble() / (ptsWidth.toDouble() * ptsHeight.toDouble())).toFloat() * 72f
                val dpi = minOf(widthDpi, maxPixelDpi, 288f).coerceAtLeast(24f)
                val buffered = renderer.renderImageWithDPI(index, dpi, ImageType.RGB)
                val bitmap = buffered.toComposeImageBitmap()
                val entryBytes = bitmap.width.toLong() * bitmap.height.toLong() * 4L
                cache.put(key, bitmap)?.let { prev ->
                    cacheBytes -= prev.width.toLong() * prev.height.toLong() * 4L
                }
                cacheBytes += entryBytes
                val iter = cache.entries.iterator()
                while ((cache.size > MAX_CACHE_ENTRIES || cacheBytes > MAX_CACHE_BYTES) && cache.size > 1 && iter.hasNext()) {
                    val eldest = iter.next()
                    cacheBytes -= eldest.value.width.toLong() * eldest.value.height.toLong() * 4L
                    iter.remove()
                }
                bitmap
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun close() {
        if (closing) return
        closing = true
        pdfCloseScope.launch {
            lock.withLock {
                if (closed) return@withLock
                closed = true
                cache.clear()
                cacheBytes = 0L
                runCatching { document.close() }
            }
        }
    }

    companion object {
        suspend fun open(bytes: ByteArray): PdfSession = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val doc = PDDocument.load(bytes)
            try {
                val count = doc.numberOfPages
                val sized = minOf(count, MAX_SIZED_PAGES)
                val aspects = ArrayList<Float>(sized)
                for (i in 0 until sized) {
                    currentCoroutineContext().ensureActive()
                    val page = doc.getPage(i)
                    val box = page.cropBox ?: page.mediaBox
                    val rotated = (page.rotation % 180) != 0
                    val w = (if (rotated) box.height else box.width).coerceAtLeast(1f)
                    val h = (if (rotated) box.width else box.height).coerceAtLeast(1f)
                    aspects.add(w / h)
                }
                currentCoroutineContext().ensureActive()
                PdfSession(doc, aspects)
            } catch (e: Throwable) {
                runCatching { doc.close() }
                throw e
            }
        }
    }
}

@Stable
internal class PdfViewState(val list: LazyListState) {
    var pages by mutableIntStateOf(0)
    var zoom by mutableFloatStateOf(1f)
    internal var ticker: HapticTicker? = null

    val page: Int by derivedStateOf {
        val info = list.layoutInfo
        val visible = info.visibleItemsInfo
        if (visible.isEmpty()) {
            list.firstVisibleItemIndex
        } else {
            val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2
            visible.firstOrNull { item -> mid in item.offset..(item.offset + item.size) }?.index
                ?: visible.minByOrNull { item -> abs((item.offset + item.size / 2) - mid) }?.index
                ?: list.firstVisibleItemIndex
        }
    }

    fun zoomBy(factor: Float) {
        val before = zoom
        val next = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        zoom = next
        if ((before > 1f && next <= 1f) || (before < MAX_ZOOM && next >= MAX_ZOOM)) ticker?.settle()
    }

    fun toggleZoom() {
        zoom = if (zoom > 1.05f) 1f else 2f
        ticker?.settle()
    }
}

private sealed interface PdfOpen {
    data object Loading : PdfOpen
    data object Failed : PdfOpen
    class Ready(val session: PdfSession) : PdfOpen
}

@Composable
internal fun PdfSurface(
    bytes: ByteArray,
    tab: PreviewTab,
    state: PdfViewState,
    surface: PreviewSurface,
    actions: PreviewActions,
    modifier: Modifier = Modifier,
) {
    var opened by remember(bytes) { mutableStateOf<PdfOpen>(PdfOpen.Loading) }
    LaunchedEffect(bytes) {
        val session = try {
            PdfSession.open(bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (session != null && !isActive) session.close() else opened = session?.let { PdfOpen.Ready(it) } ?: PdfOpen.Failed
    }
    DisposableEffect(bytes) { onDispose { (opened as? PdfOpen.Ready)?.session?.close() } }
    when (val result = opened) {
        PdfOpen.Loading -> ImageSkeleton(modifier)
        PdfOpen.Failed -> NoticeCard(
            icon = PreviewIcons.File,
            title = stringResource(R.string.preview_cant_show_title),
            body = stringResource(R.string.panel_failed),
            modifier = modifier,
            action = { SaveCopyButton(actions) },
        )
        is PdfOpen.Ready -> PdfPages(result.session, tab, state, surface, actions, modifier)
    }
}

@Composable
private fun PdfPages(
    session: PdfSession,
    tab: PreviewTab,
    state: PdfViewState,
    surface: PreviewSurface,
    actions: PreviewActions,
    modifier: Modifier,
) {
    val colors = DsTheme.colors
    val density = LocalDensity.current
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val pagesLabel = stringResource(R.string.preview_pdf_pages, session.pageCount)
    LaunchedEffect(session, pagesLabel) {
        state.pages = session.pageCount
        tab.detail = pagesLabel
    }
    val full = surface == PreviewSurface.Full
    val horizontal = rememberScrollState()
    val ticker = rememberHapticTicker()
    SideEffect { state.ticker = ticker }
    LaunchedEffect(state, ticker) {
        var lastPage = state.page
        var changedWhileScrolling = false
        launch {
            snapshotFlow { state.page }.collect { page ->
                if (page != lastPage) {
                    lastPage = page
                    changedWhileScrolling = true
                    ticker.cross()
                }
            }
        }
        snapshotFlow { state.list.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && changedWhileScrolling) {
                changedWhileScrolling = false
                ticker.settle()
            }
        }
    }
    val renderWidth = ((viewport.width - with(density) { (DsSpacing.small * 2).roundToPx() }) * state.zoom / 64f)
        .roundToInt().times(64).coerceAtLeast(64)
    val pageWidth = with(density) { ((viewport.width - (DsSpacing.small * 2).roundToPx()) * state.zoom).toDp() }
    PreviewFrame(
        modifier
            .onSizeChanged { viewport = it }
            .then(if (full) Modifier.pinch { state.zoomBy(it) } else Modifier)
            .pointerInput(full) {
                detectTapGestures(
                    onDoubleTap = { if (full) state.toggleZoom() },
                    onTap = { if (!full) actions.onOpenFull?.invoke() },
                )
            },
        framed = !full,
    ) {
        if (viewport.width > 0) {
            Box(Modifier.fillMaxSize().horizontalScroll(horizontal)) {
                LazyColumn(
                    Modifier.width(pageWidth + DsSpacing.small * 2).fillMaxHeight(),
                    state = state.list,
                    contentPadding = PaddingValues(DsSpacing.small),
                    verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
                ) {
                    items(session.pageCount, key = { it }) { index ->
                        PdfPage(session, index, renderWidth)
                    }
                }
            }
        }
        if (session.pageCount > 0) {
            Text(
                "${state.page + 1} / ${session.pageCount}",
                style = DsType.mono12,
                color = colors.labelPrimary,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(DsSpacing.medium)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(colors.bgLayer3)
                    .padding(horizontal = DsSpacing.medium, vertical = DsSpacing.xsmall)
                    .semantics { contentDescription = "${state.page + 1} / ${session.pageCount}" },
            )
        }
    }
}

@Composable
private fun PdfPage(session: PdfSession, index: Int, widthPx: Int) {
    val colors = DsTheme.colors
    val aspect = session.aspects.getOrNull(index) ?: (1f / 1.414f)
    var bitmap by remember(session, index) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(session, index, widthPx) {
        session.render(index, widthPx)?.let { bitmap = it }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(DsShapes.chip)
            .then(if (bitmap == null) Modifier.skeleton(colors.bgLayer2, colors.borderL2, DsShapes.chip) else Modifier),
    ) {
        bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
    }
}

private fun Modifier.pinch(onZoom: (Float) -> Unit): Modifier = pointerInput(onZoom) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                val factor = event.calculateZoom()
                if (factor != 1f) {
                    onZoom(factor)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            }
        } while (event.changes.any { it.pressed })
    }
}
