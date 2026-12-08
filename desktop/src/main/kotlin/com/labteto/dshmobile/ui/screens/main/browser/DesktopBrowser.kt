package com.labteto.dshmobile.ui.screens.main.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.HostConfig
import com.labteto.dshmobile.core.browser.AddressInput
import com.labteto.dshmobile.core.browser.AddressRefusal
import com.labteto.dshmobile.core.browser.AddressScope
import com.labteto.dshmobile.core.browser.BrowserConnection
import com.labteto.dshmobile.core.browser.BrowserReach
import com.labteto.dshmobile.core.browser.browserConnectionOf
import com.labteto.dshmobile.core.browser.browserReach
import com.labteto.dshmobile.core.browser.mentionedLocalAddresses
import com.labteto.dshmobile.core.browser.parseBrowserAddress
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.ui.components.DsButton
import com.labteto.dshmobile.ui.components.DsButtonSize
import com.labteto.dshmobile.ui.components.DsButtonVariant
import com.labteto.dshmobile.ui.components.DsIconButton
import com.labteto.dshmobile.ui.components.DsIconMenu
import com.labteto.dshmobile.ui.components.DsPill
import com.labteto.dshmobile.ui.components.DsToastHost
import com.labteto.dshmobile.ui.components.FeatherIcons
import com.labteto.dshmobile.ui.components.MenuItem
import com.labteto.dshmobile.ui.components.clickable
import com.labteto.dshmobile.ui.components.rememberDsToast
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.theme.DsShapes
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType
import java.awt.Desktop
import java.io.IOException
import java.net.IDN
import java.net.URI
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.skia.Image as SkiaImage

private const val MAX_PAGE_BYTES = 4 * 1024 * 1024

internal fun idnToAscii(host: String): String? = try {
    IDN.toASCII(host, IDN.ALLOW_UNASSIGNED)
} catch (_: IllegalArgumentException) {
    null
}

internal data class BrowserEndpoint(
    val connection: BrowserConnection,
    val host: String?,
    val port: Int?,
    val secure: Boolean,
)

internal fun browserEndpointOf(active: HostConfig?, panelHost: String): BrowserEndpoint {
    val host = active?.takeIf { "${it.baseUrl}|${it.id}" == panelHost }
    return BrowserEndpoint(
        connection = browserConnectionOf(
            connected = host != null,
            isRelay = host?.isRelay == true,
            isLoopback = host?.isLoopback == true,
        ),
        host = host?.host,
        port = host?.port,
        secure = host?.useTls == true,
    )
}

internal fun browserProblemFor(raw: String, endpoint: BrowserEndpoint): BrowserProblem? =
    when (val input = parseBrowserAddress(raw, ::idnToAscii)) {
        is AddressInput.Refused -> BrowserProblem.Refused(input.reason, input.scheme, typed = raw)
        is AddressInput.Web -> when (
            val reach = browserReach(input.address, endpoint.connection, endpoint.host, endpoint.port, endpoint.secure)
        ) {
            BrowserReach.Open -> null
            BrowserReach.HarnessItself -> BrowserProblem.HarnessItself(input.address.url)
            is BrowserReach.HarnessLoopback -> BrowserProblem.HarnessLoopback(
                input.address.url,
                reach.onHarnessAddress,
                relay = endpoint.connection == BrowserConnection.Relay,
            )
        }
    }

internal data class BrowserShown(
    val address: String?,
    val title: String,
    val marked: Boolean,
    val reloadable: Boolean,
)

internal fun browserShown(live: Boolean, url: String?, title: String?, problem: BrowserProblem?): BrowserShown {
    fun hostOrEmpty(of: String?): String = of?.let(::hostOf).orEmpty()
    return when (problem) {
        null ->
            if (live && url != null) {
                BrowserShown(address = url, title = title ?: hostOrEmpty(url), marked = true, reloadable = true)
            } else {
                BrowserShown(address = null, title = "", marked = false, reloadable = false)
            }
        is BrowserProblem.Refused -> BrowserShown(address = problem.typed, title = "", marked = false, reloadable = false)
        is BrowserProblem.HarnessLoopback -> BrowserShown(problem.url, hostOrEmpty(problem.url), marked = false, reloadable = false)
        is BrowserProblem.HarnessItself -> BrowserShown(problem.url, hostOrEmpty(problem.url), marked = false, reloadable = false)
        is BrowserProblem.LoadFailed -> BrowserShown(problem.url, hostOrEmpty(problem.url), marked = false, reloadable = url != null)
        is BrowserProblem.Tls -> BrowserShown(problem.url, hostOrEmpty(problem.url), marked = false, reloadable = url != null)
        BrowserProblem.Crashed -> BrowserShown(url, hostOrEmpty(url), marked = false, reloadable = url != null)
    }
}

internal fun hostOf(url: String): String =
    (parseBrowserAddress(url, ::idnToAscii) as? AddressInput.Web)?.address?.host ?: url

internal data class PageLink(val label: String, val href: String)

internal sealed interface HtmlBlock {
    data class Heading(val level: Int, val text: String) : HtmlBlock
    data class Paragraph(val text: String) : HtmlBlock
    data class Bullet(val text: String) : HtmlBlock
    data class Code(val text: String) : HtmlBlock
    data class LinkRow(val label: String, val href: String) : HtmlBlock
}

internal sealed interface LoadedContent {
    data class Html(val blocks: List<HtmlBlock>, val links: List<PageLink>, val rawHtml: String) : LoadedContent
    data class PlainText(val text: String) : LoadedContent
    data class Picture(val bitmap: ImageBitmap, val width: Int, val height: Int) : LoadedContent
    data class Binary(val contentType: String, val sizeBytes: Long) : LoadedContent
}

internal data class LoadedPage(
    val url: String,
    val statusCode: Int,
    val statusMessage: String,
    val contentType: String,
    val title: String?,
    val content: LoadedContent,
)

private class MemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val list = store.computeIfAbsent(url.host) { mutableListOf() }
        synchronized(list) {
            for (cookie in cookies) {
                list.removeAll { it.name == cookie.name && it.path == cookie.path && it.domain == cookie.domain }
                if (cookie.expiresAt >= System.currentTimeMillis()) {
                    list.add(cookie)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val result = mutableListOf<Cookie>()
        for ((_, list) in store) {
            synchronized(list) {
                list.removeAll { it.expiresAt < now }
                list.filterTo(result) { it.matches(url) }
            }
        }
        return result
    }

    fun clear() {
        store.clear()
    }
}

private sealed interface FetchResult {
    data class Gated(val problem: BrowserProblem) : FetchResult
    data class Loaded(val page: LoadedPage, val notice: BrowserNotice?) : FetchResult
}

internal class BrowserViewHolder(private val state: BrowserTabState) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cookieJar = MemoryCookieJar()
    private val httpClient = SHARED_HTTP_CLIENT.newBuilder()
        .cookieJar(cookieJar)
        .build()

    private val history = mutableListOf<String>()
    private var historyIndex = -1
    private val requestSerial = AtomicInteger(0)
    private var activeJob: Job? = null
    private var activeCall: Call? = null

    var loadedPage by mutableStateOf<LoadedPage?>(null)
        private set

    val hasView: Boolean get() = loadedPage != null

    var gate: ((String) -> BrowserProblem?)? = null

    fun load(url: String) {
        navigateTo(url, recordHistory = true)
    }

    fun reload() {
        val target = state.url ?: history.getOrNull(historyIndex) ?: return
        navigateTo(target, recordHistory = false)
    }

    fun stop() {
        requestSerial.incrementAndGet()
        activeCall?.cancel()
        activeCall = null
        activeJob?.cancel()
        activeJob = null
        state.loading = false
        state.progress = 0
    }

    fun goBack(): Boolean {
        if (historyIndex <= 0) return false
        historyIndex--
        updateHistoryFlags()
        navigateTo(history[historyIndex], recordHistory = false)
        return true
    }

    fun goForward(): Boolean {
        if (historyIndex < 0 || historyIndex >= history.lastIndex) return false
        historyIndex++
        updateHistoryFlags()
        navigateTo(history[historyIndex], recordHistory = false)
        return true
    }

    fun clearSiteData() {
        stop()
        cookieJar.clear()
        history.clear()
        historyIndex = -1
        loadedPage = null
        state.closePage()
        state.lastUrl = null
        updateHistoryFlags()
    }

    fun dispose() {
        stop()
        scope.cancel()
    }

    private fun updateHistoryFlags() {
        state.canGoBack = historyIndex > 0
        state.canGoForward = historyIndex in 0 until history.lastIndex
    }

    private fun navigateTo(url: String, recordHistory: Boolean) {
        val serial = requestSerial.incrementAndGet()
        activeCall?.cancel()
        activeCall = null
        activeJob?.cancel()

        state.problem = null
        state.notice = null
        state.url = url
        state.lastUrl = url
        state.loading = true
        state.progress = 20

        if (recordHistory) {
            if (historyIndex < history.lastIndex) {
                history.subList(historyIndex + 1, history.size).clear()
            }
            if (history.lastOrNull() != url) {
                history.add(url)
            }
            historyIndex = history.lastIndex
            updateHistoryFlags()
        }

        activeJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { fetchPage(url) }
                if (requestSerial.get() != serial) return@launch
                when (result) {
                    is FetchResult.Gated -> {
                        state.loading = false
                        state.progress = 0
                        state.problem = result.problem
                    }
                    is FetchResult.Loaded -> {
                        val page = result.page
                        loadedPage = page
                        state.url = page.url
                        state.lastUrl = page.url
                        state.title = page.title ?: hostOf(page.url)
                        state.live = true
                        state.problem = null
                        state.notice = result.notice
                        state.loading = false
                        state.progress = 100
                        if (recordHistory && historyIndex in history.indices) {
                            history[historyIndex] = page.url
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SSLException) {
                if (requestSerial.get() != serial) return@launch
                state.loading = false
                state.progress = 0
                state.problem = BrowserProblem.Tls(url)
            } catch (e: Exception) {
                if (requestSerial.get() != serial) return@launch
                state.loading = false
                state.progress = 0
                state.problem = BrowserProblem.LoadFailed(url, e.message ?: e.javaClass.simpleName)
            } finally {
                if (requestSerial.get() == serial) {
                    activeCall = null
                }
            }
        }
    }

    private fun fetchPage(url: String): FetchResult {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "DSH-Connect-Desktop/1.0")
            .header("Accept", "text/html,application/xhtml+xml,application/json,text/plain,image/*,*/*;q=0.8")
            .get()
            .build()
        val call = httpClient.newCall(req)
        activeCall = call
        val response = call.execute()
        response.use { resp ->
            val finalUrl = resp.request.url.toString()
            val gatedProblem = gate?.invoke(finalUrl)
            if (gatedProblem != null) {
                return FetchResult.Gated(gatedProblem)
            }
            val rawContentType = resp.header("Content-Type").orEmpty()
            val mime = rawContentType.substringBefore(';').trim().lowercase()
            val disposition = resp.header("Content-Disposition").orEmpty()
            val contentLength = resp.body?.contentLength() ?: -1L
            var notice: BrowserNotice? = null
            if (disposition.contains("attachment", ignoreCase = true) || contentLength > MAX_PAGE_BYTES) {
                notice = BrowserNotice.Download
            }

            val bytes = resp.body?.byteStream()?.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(buf)
                    if (read < 0) break
                    val remaining = MAX_PAGE_BYTES - total
                    if (remaining <= 0) {
                        notice = BrowserNotice.Download
                        break
                    }
                    val toWrite = minOf(read, remaining)
                    out.write(buf, 0, toWrite)
                    total += toWrite
                }
                out.toByteArray()
            } ?: ByteArray(0)

            val charset = parseCharset(rawContentType)
            val content: LoadedContent
            var pageTitle: String? = null
            when {
                mime.startsWith("image/") -> {
                    val bitmap = runCatching {
                        SkiaImage.makeFromEncoded(bytes).use { img -> img.toComposeImageBitmap() }
                    }.getOrNull()
                    content = if (bitmap != null) {
                        LoadedContent.Picture(bitmap, bitmap.width, bitmap.height)
                    } else {
                        LoadedContent.Binary(mime.ifEmpty { "application/octet-stream" }, bytes.size.toLong())
                    }
                }
                mime.contains("html") || mime.contains("xhtml") || (mime.isEmpty() && looksLikeHtml(bytes)) -> {
                    val html = String(bytes, charset)
                    val parsed = parseHtmlForReader(html, finalUrl)
                    pageTitle = parsed.title
                    content = LoadedContent.Html(parsed.blocks, parsed.links, html)
                }
                mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") ||
                    mime.contains("javascript") || mime.contains("ecmascript") -> {
                    content = LoadedContent.PlainText(String(bytes, charset))
                }
                else -> {
                    content = LoadedContent.Binary(mime.ifEmpty { "application/octet-stream" }, bytes.size.toLong())
                }
            }
            return FetchResult.Loaded(
                page = LoadedPage(
                    url = finalUrl,
                    statusCode = resp.code,
                    statusMessage = resp.message,
                    contentType = rawContentType.ifBlank { mime.ifBlank { "unknown" } },
                    title = pageTitle,
                    content = content,
                ),
                notice = notice,
            )
        }
    }

    private companion object {
        val SHARED_HTTP_CLIENT: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}

internal fun openExternalBrowser(url: String): Boolean {
    val parsed = parseBrowserAddress(url, ::idnToAscii) as? AddressInput.Web ?: return false
    val safeUrl = parsed.address.url
    Thread({
        val openedViaAwt = runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(safeUrl))
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (!openedViaAwt) {
            val os = System.getProperty("os.name", "").lowercase()
            runCatching {
                when {
                    os.contains("linux") -> ProcessBuilder("xdg-open", safeUrl).start()
                    os.contains("mac") -> ProcessBuilder("open", safeUrl).start()
                    os.contains("win") -> ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", safeUrl).start()
                }
            }.onFailure {
                DesktopRuntime.logEvent("desktop browser open failed ($safeUrl): ${it.message}")
            }
        }
    }, "dsh-open-browser").apply { isDaemon = true }.start()
    return true
}

@Composable
internal fun rememberBrowserViewHolder(state: BrowserTabState): BrowserViewHolder {
    val holder = remember(state) { BrowserViewHolder(state) }
    DisposableEffect(holder) {
        onDispose { holder.dispose() }
    }
    return holder
}

@Composable
internal fun BrowserSection(
    store: SessionStore,
    key: ComposerKey,
    state: BrowserTabState,
    holder: BrowserViewHolder,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val toast = rememberDsToast()
    val connectionState by store.connectionState.collectAsStateWithLifecycle()
    val endpoint = remember(connectionState.host, key.host) { browserEndpointOf(connectionState.host, key.host) }
    fun problemOf(raw: String): BrowserProblem? =
        browserProblemFor(raw, endpoint)?.takeUnless { it is BrowserProblem.HarnessLoopback && state.phoneLoopback }
    holder.gate = { problemOf(it) }

    fun open(raw: String) {
        if (raw.isBlank()) return
        val problem = problemOf(raw)
        if (problem == null) {
            val url = (parseBrowserAddress(raw, ::idnToAscii) as AddressInput.Web).address.url
            holder.load(url)
        } else {
            state.problem = problem
        }
    }

    fun openUnchecked(url: String) = holder.load(url)

    LaunchedEffect(state.pending) {
        state.pending?.let {
            state.pending = null
            open(it)
        }
    }

    val noApp = stringResource(R.string.browser_no_app)
    val cleared = stringResource(R.string.browser_data_cleared)
    val copied = stringResource(R.string.common_copied)
    val showsPage = state.live && holder.hasView
    val shown = browserShown(showsPage, state.url, state.title, state.problem)
    val menuUrl = shown.address.takeIf { state.problem !is BrowserProblem.Refused }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DsSpacing.xsmall)) {
        BrowserToolbar(
            state = state,
            shown = shown,
            externalUrl = menuUrl,
            onBack = { holder.goBack() },
            onForward = { holder.goForward() },
            onReload = { holder.reload() },
            onStop = { holder.stop() },
            onOpenExternal = { url -> if (!openExternalBrowser(url)) toast.second(noApp) },
            menu = menuUrl?.let { url ->
                listOf(
                    MenuItem(stringResource(R.string.browser_open_external), FeatherIcons.ExternalLink) {
                        if (!openExternalBrowser(url)) toast.second(noApp)
                    },
                    MenuItem(stringResource(R.string.browser_copy_link), Icons.Filled.ContentCopy) {
                        clipboard.setText(AnnotatedString(url))
                        toast.second(copied)
                    },
                    MenuItem(stringResource(R.string.browser_clear_data), Icons.Filled.DeleteOutline) {
                        holder.clearSiteData()
                        toast.second(cleared)
                    },
                )
            },
        )
        AddressField(url = shown.address, marked = shown.marked, onGo = { open(it) })
        if (state.loading) {
            val loadingLabel = stringResource(R.string.common_loading)
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp).semantics { contentDescription = loadingLabel },
                color = DsTheme.colors.accent,
                trackColor = DsTheme.colors.borderL1,
            )
        }
        state.notice?.let { notice ->
            NoticeRow(
                text = stringResource(
                    if (notice == BrowserNotice.Download) R.string.browser_download_notice else R.string.browser_file_notice,
                ),
                onOpen = state.url?.let { url -> { if (!openExternalBrowser(url)) toast.second(noApp) } },
                onDismiss = { state.notice = null },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val problem = state.problem
            val page = holder.loadedPage
            when {
                problem != null -> ProblemPage(
                    problem = problem,
                    onOpen = { openUnchecked(it) },
                    onOpenOnPhone = {
                        state.phoneLoopback = true
                        openUnchecked(it)
                    },
                    onOpenExternal = { url -> if (!openExternalBrowser(url)) toast.second(noApp) },
                    onReload = { holder.reload() },
                )
                showsPage && page != null -> DesktopPageView(
                    page = page,
                    onNavigate = { open(it) },
                    onOpenExternal = { url -> if (!openExternalBrowser(url)) toast.second(noApp) },
                )
                else -> StartPage(
                    store = store,
                    key = key,
                    connection = endpoint.connection,
                    lastUrl = state.lastUrl,
                    onOpen = { open(it) },
                )
            }
            DsToastHost(toast, belowStatusBar = false)
        }
    }
}

@Composable
private fun BrowserToolbar(
    state: BrowserTabState,
    shown: BrowserShown,
    externalUrl: String?,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onStop: () -> Unit,
    onOpenExternal: (String) -> Unit,
    menu: List<MenuItem>?,
) {
    val colors = DsTheme.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        DsIconButton(
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.common_back),
            onClick = onBack,
            enabled = state.canGoBack,
        )
        DsIconButton(
            icon = Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = stringResource(R.string.browser_forward),
            onClick = onForward,
            enabled = state.canGoForward,
        )
        if (state.loading) {
            DsIconButton(
                icon = Icons.Filled.Close,
                contentDescription = stringResource(R.string.browser_stop),
                onClick = onStop,
            )
        } else {
            DsIconButton(
                icon = FeatherIcons.RefreshCw,
                contentDescription = stringResource(R.string.browser_reload),
                onClick = onReload,
                enabled = shown.reloadable,
            )
        }
        Text(
            shown.title,
            style = DsType.small13Strong,
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = DsSpacing.xsmall),
        )
        if (externalUrl != null) {
            DsIconButton(
                icon = FeatherIcons.ExternalLink,
                contentDescription = stringResource(R.string.browser_open_external),
                onClick = { onOpenExternal(externalUrl) },
                tint = colors.accent,
                iconSize = 18.dp,
            )
        }
        if (menu != null) {
            DsIconMenu(
                icon = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.ink_chat_more),
                items = menu,
                tint = colors.labelSecondary,
            )
        }
    }
}

@Composable
private fun AddressField(url: String?, marked: Boolean, onGo: (String) -> Unit) {
    val colors = DsTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var value by remember { mutableStateOf(TextFieldValue(url.orEmpty())) }
    LaunchedEffect(url, focused) {
        if (!focused && value.text != url.orEmpty()) value = TextFieldValue(url.orEmpty())
    }
    val focusManager = LocalFocusManager.current
    val label = stringResource(R.string.browser_address)
    val address = remember(url) { url?.let { (parseBrowserAddress(it, ::idnToAscii) as? AddressInput.Web)?.address } }
    val secure = address?.secure == true
    val showMark = marked && address != null && (secure || address.scope != AddressScope.Loopback)

    fun submit() {
        focusManager.clearFocus()
        onGo(value.text)
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.xsmall),
        ) {
            BasicTextField(
                value = value,
                onValueChange = { value = it.copy(text = it.text.replace('\n', ' ').replace('\r', ' ')) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = DsSpacing.touchTarget)
                    .clip(DsShapes.control)
                    .background(colors.bgLayer2)
                    .border(1.dp, if (focused) colors.accent else colors.borderL2, DsShapes.control)
                    .onFocusChanged { if (it.isFocused) value = value.copy(selection = TextRange(0, value.text.length)) }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Enter || ev.key == Key.NumPadEnter)) {
                            submit()
                            true
                        } else {
                            false
                        }
                    }
                    .semantics { contentDescription = label },
                textStyle = DsType.mono13.copy(color = colors.labelPrimary, textDirection = TextDirection.Ltr),
                cursorBrush = SolidColor(colors.accent),
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { submit() }),
                interactionSource = interaction,
                decorationBox = { inner ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = DsSpacing.touchTarget).padding(horizontal = DsSpacing.medium),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (showMark && !focused) {
                            Icon(
                                if (secure) Icons.Filled.Lock else Icons.Filled.Public,
                                contentDescription = stringResource(if (secure) R.string.browser_secure else R.string.browser_not_secure),
                                modifier = Modifier.size(16.dp),
                                tint = if (secure) colors.labelSecondary else colors.warnText,
                            )
                            Spacer(Modifier.width(DsSpacing.xsmall))
                        }
                        Box(Modifier.weight(1f)) {
                            if (value.text.isEmpty()) {
                                Text(label, style = DsType.mono13, color = colors.labelTertiary, maxLines = 1)
                            }
                            inner()
                        }
                    }
                },
            )
            DsButton(
                text = "Go",
                onClick = { submit() },
                enabled = value.text.isNotBlank(),
                variant = DsButtonVariant.Outline,
                size = DsButtonSize.Small,
            )
        }
    }
}

@Composable
private fun DesktopPageView(
    page: LoadedPage,
    onNavigate: (String) -> Unit,
    onOpenExternal: (String) -> Unit,
) {
    val colors = DsTheme.colors
    var showSource by remember(page.url) { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .clip(DsShapes.code)
            .background(colors.bgLayer1)
            .border(1.dp, colors.borderL1, DsShapes.code),
    ) {
        // Status & view-mode header
        Row(
            Modifier
                .fillMaxWidth()
                .background(colors.bgLayer2)
                .padding(horizontal = DsSpacing.medium, vertical = DsSpacing.xsmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.small),
        ) {
            val statusColor = if (page.statusCode in 200..399) colors.accent else colors.error
            Text(
                "${page.statusCode} ${page.statusMessage}".trim(),
                style = DsType.mono12,
                color = statusColor,
                maxLines = 1,
            )
            Text(
                page.contentType.substringBefore(';'),
                style = DsType.mono12,
                color = colors.labelTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (page.content is LoadedContent.Html) {
                DsPill(
                    text = if (showSource) "Reader" else "HTML",
                    selected = showSource,
                    onClick = { showSource = !showSource },
                )
            }
            DsButton(
                text = stringResource(R.string.browser_open_external),
                onClick = { onOpenExternal(page.url) },
                variant = DsButtonVariant.Ghost,
                size = DsButtonSize.Small,
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (val content = page.content) {
                is LoadedContent.Picture -> {
                    Box(Modifier.fillMaxSize().padding(DsSpacing.medium), contentAlignment = Alignment.Center) {
                        androidx.compose.foundation.Image(
                            bitmap = content.bitmap,
                            contentDescription = page.title ?: page.url,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    }
                }
                is LoadedContent.PlainText -> {
                    SelectionContainer {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(DsSpacing.medium),
                        ) {
                            Text(
                                content.text,
                                style = DsType.mono13,
                                color = colors.labelPrimary,
                            )
                        }
                    }
                }
                is LoadedContent.Binary -> {
                    Box(Modifier.fillMaxSize().padding(DsSpacing.large), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
                        ) {
                            Text(
                                "${content.contentType} (${content.sizeBytes} bytes)",
                                style = DsType.mono13,
                                color = colors.labelSecondary,
                            )
                            DsButton(
                                text = stringResource(R.string.browser_open_external),
                                onClick = { onOpenExternal(page.url) },
                                variant = DsButtonVariant.Primary,
                            )
                        }
                    }
                }
                is LoadedContent.Html -> {
                    if (showSource) {
                        SelectionContainer {
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(DsSpacing.medium),
                            ) {
                                Text(content.rawHtml, style = DsType.mono12, color = colors.labelPrimary)
                            }
                        }
                    } else {
                        SelectionContainer {
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(DsSpacing.medium),
                                verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
                            ) {
                                if (content.blocks.isEmpty()) {
                                    Text(
                                        page.title ?: page.url,
                                        style = DsType.title17,
                                        color = colors.labelPrimary,
                                    )
                                    Text(
                                        "This page renders primarily via client-side scripts. Open it in your system browser for full interactive rendering.",
                                        style = DsType.std14,
                                        color = colors.labelSecondary,
                                    )
                                    DsButton(
                                        text = stringResource(R.string.browser_open_external),
                                        onClick = { onOpenExternal(page.url) },
                                        variant = DsButtonVariant.Primary,
                                    )
                                } else {
                                    content.blocks.forEach { block ->
                                        when (block) {
                                            is HtmlBlock.Heading -> Text(
                                                block.text,
                                                style = if (block.level <= 2) DsType.title17 else DsType.rowTitle,
                                                color = colors.labelPrimary,
                                                modifier = Modifier.padding(top = DsSpacing.xsmall),
                                            )
                                            is HtmlBlock.Paragraph -> Text(
                                                block.text,
                                                style = DsType.std14,
                                                color = colors.labelPrimary,
                                            )
                                            is HtmlBlock.Bullet -> Text(
                                                "• ${block.text}",
                                                style = DsType.std14,
                                                color = colors.labelPrimary,
                                                modifier = Modifier.padding(start = DsSpacing.small),
                                            )
                                            is HtmlBlock.Code -> Box(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .clip(DsShapes.code)
                                                    .background(colors.codeBlockBg)
                                                    .border(1.dp, colors.borderL1, DsShapes.code)
                                                    .padding(DsSpacing.small),
                                            ) {
                                                Text(block.text, style = DsType.mono12, color = colors.labelPrimary)
                                            }
                                            is HtmlBlock.LinkRow -> Text(
                                                block.label,
                                                style = DsType.std14.copy(textDecoration = TextDecoration.Underline),
                                                color = colors.accent,
                                                modifier = Modifier.clickable(role = Role.Button) { onNavigate(block.href) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StartPage(
    store: SessionStore,
    key: ComposerKey,
    connection: BrowserConnection,
    lastUrl: String?,
    onOpen: (String) -> Unit,
) {
    val colors = DsTheme.colors
    val conversation by store.currentConversation.collectAsStateWithLifecycle()
    val currentSessionId by store.currentSessionId.collectAsStateWithLifecycle()
    val mentioned = remember(conversation?.nodes, currentSessionId, key.sessionId) {
        if (key.sessionId == currentSessionId) mentionedLocalAddresses(conversation?.nodes.orEmpty()) else emptyList()
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = DsSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
    ) {
        Icon(FeatherIcons.Globe, contentDescription = null, modifier = Modifier.size(28.dp), tint = colors.accent)
        Text(stringResource(R.string.browser_start_title), style = DsType.title17, color = colors.labelPrimary)
        Text(stringResource(R.string.browser_start_body), style = DsType.std14, color = colors.labelSecondary)
        connectionNote(connection)?.let { Text(stringResource(it), style = DsType.std14, color = colors.labelSecondary) }
        if (lastUrl != null) {
            SectionLabel(stringResource(R.string.browser_last_page))
            AddressChoice(lastUrl, onClick = { onOpen(lastUrl) }, actionLabel = stringResource(R.string.browser_open_again))
        }
        if (mentioned.isNotEmpty()) {
            SectionLabel(stringResource(R.string.browser_from_chat))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(DsSpacing.small),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
            ) {
                mentioned.forEach { url -> AddressChoice(url, onClick = { onOpen(url) }) }
            }
        }
    }
}

internal fun connectionNote(connection: BrowserConnection): Int? = when (connection) {
    BrowserConnection.ThisDevice -> R.string.browser_note_this_device
    BrowserConnection.LocalNetwork -> R.string.browser_note_lan
    BrowserConnection.Relay -> R.string.browser_note_relay
    BrowserConnection.Offline -> null
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = DsType.label12, color = DsTheme.colors.labelTertiary, modifier = Modifier.padding(top = DsSpacing.small))
}

@Composable
private fun AddressChoice(url: String, onClick: () -> Unit, actionLabel: String? = null) {
    val colors = DsTheme.colors
    val description = actionLabel?.let { "$it: $url" } ?: url
    Row(
        Modifier
            .heightIn(min = DsSpacing.touchTarget)
            .clip(DsShapes.control)
            .background(colors.bgLayer2)
            .border(1.dp, colors.borderL2, DsShapes.control)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = DsSpacing.medium, vertical = DsSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DsSpacing.xsmall),
    ) {
        Icon(FeatherIcons.Globe, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.labelSecondary)
        LtrText(url, DsType.mono12, colors.labelPrimary, maxLines = 2)
    }
}

@Composable
private fun LtrText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    color: androidx.compose.ui.graphics.Color,
    maxLines: Int,
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Text(
            text,
            style = style.copy(textDirection = TextDirection.Ltr),
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun NoticeRow(text: String, onOpen: (() -> Unit)?, onDismiss: () -> Unit) {
    val colors = DsTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .clip(DsShapes.control)
            .background(colors.warnTertiary)
            .border(1.dp, colors.warnBorder, DsShapes.control)
            .padding(start = DsSpacing.medium, top = DsSpacing.small, end = DsSpacing.small, bottom = DsSpacing.tiny),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(FeatherIcons.Info, contentDescription = null, modifier = Modifier.padding(top = 3.dp).size(16.dp), tint = colors.warnText)
            Spacer(Modifier.width(DsSpacing.small))
            Text(text, style = DsType.small13, color = colors.labelPrimary, modifier = Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (onOpen != null) {
                DsButton(
                    stringResource(R.string.browser_open_external),
                    onClick = onOpen,
                    variant = DsButtonVariant.Ghost,
                    size = DsButtonSize.Small,
                )
            }
            DsButton(
                stringResource(R.string.browser_dismiss_notice),
                onClick = onDismiss,
                variant = DsButtonVariant.Ghost,
                size = DsButtonSize.Small,
            )
        }
    }
}

@Composable
private fun ProblemPage(
    problem: BrowserProblem,
    onOpen: (String) -> Unit,
    onOpenOnPhone: (String) -> Unit,
    onOpenExternal: (String) -> Unit,
    onReload: () -> Unit,
) {
    val colors = DsTheme.colors
    val title: String
    val body: String
    var url: String? = null
    when (problem) {
        is BrowserProblem.HarnessLoopback -> {
            title = stringResource(R.string.browser_loopback_title)
            body = stringResource(if (problem.relay) R.string.browser_loopback_relay else R.string.browser_loopback_lan)
            url = problem.url
        }
        is BrowserProblem.HarnessItself -> {
            title = stringResource(R.string.browser_harness_title)
            body = stringResource(R.string.browser_harness_body)
            url = problem.url
        }
        is BrowserProblem.Refused -> {
            title = stringResource(
                if (problem.reason == AddressRefusal.UnsupportedScheme) R.string.browser_scheme_title else R.string.browser_refused_title,
            )
            body = when (problem.reason) {
                AddressRefusal.UnsupportedScheme -> stringResource(R.string.browser_scheme_body, problem.scheme.orEmpty())
                AddressRefusal.Credentials -> stringResource(R.string.browser_credentials_body)
                AddressRefusal.Empty, AddressRefusal.TooLong, AddressRefusal.Invalid -> stringResource(R.string.browser_invalid_body)
            }
        }
        is BrowserProblem.LoadFailed -> {
            title = stringResource(R.string.browser_load_title)
            body = stringResource(R.string.browser_load_body)
            url = problem.url
        }
        is BrowserProblem.Tls -> {
            title = stringResource(R.string.browser_tls_title)
            body = stringResource(R.string.browser_tls_body)
            url = problem.url
        }
        BrowserProblem.Crashed -> {
            title = stringResource(R.string.browser_load_title)
            body = stringResource(R.string.browser_crashed)
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = DsSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
    ) {
        Icon(FeatherIcons.AlertTriangle, contentDescription = null, modifier = Modifier.size(28.dp), tint = colors.warnText)
        Text(title, style = DsType.title17, color = colors.labelPrimary)
        url?.let { LtrText(it, DsType.mono12, colors.labelSecondary, maxLines = 3) }
        Text(body, style = DsType.std14, color = colors.labelSecondary)
        (problem as? BrowserProblem.LoadFailed)?.detail?.let {
            LtrText(it, DsType.mono12, colors.labelTertiary, maxLines = 2)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
            when (problem) {
                is BrowserProblem.HarnessLoopback -> {
                    problem.alternative?.let { alternative ->
                        val hostLabel = (parseBrowserAddress(alternative) as? AddressInput.Web)?.address?.let { a ->
                            a.host + (a.port?.let { ":$it" } ?: "")
                        } ?: alternative
                        DsButton(
                            stringResource(R.string.browser_try_on, hostLabel),
                            onClick = { onOpen(alternative) },
                            allowWrap = true,
                        )
                    }
                    DsButton(
                        stringResource(R.string.browser_open_on_phone),
                        onClick = { onOpenOnPhone(problem.url) },
                        variant = DsButtonVariant.Outline,
                        allowWrap = true,
                    )
                }
                is BrowserProblem.LoadFailed, is BrowserProblem.Crashed -> {
                    DsButton(stringResource(R.string.common_retry), onClick = onReload, variant = DsButtonVariant.Outline)
                    url?.let { target ->
                        DsButton(
                            stringResource(R.string.browser_open_external),
                            onClick = { onOpenExternal(target) },
                            variant = DsButtonVariant.Primary,
                        )
                    }
                }
                is BrowserProblem.Tls -> {
                    url?.let { target ->
                        DsButton(
                            stringResource(R.string.browser_open_external),
                            onClick = { onOpenExternal(target) },
                            variant = DsButtonVariant.Outline,
                        )
                    }
                }
                else -> Unit
            }
        }
    }
}

// ---- Lightweight HTML reader helpers -------------------------------------------------------

private data class ParsedHtmlPage(
    val title: String?,
    val blocks: List<HtmlBlock>,
    val links: List<PageLink>,
)

private val TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val STRIP_NOISE_REGEX = Regex(
    """<(script|style|noscript|template|svg)[^>]*>.*?</\1>|<!--.*?-->""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val BLOCK_REGEX = Regex(
    """<(h[1-6]|p|li|pre|a)\b([^>]*)>(.*?)</\1>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val HREF_REGEX = Regex("""href\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE)
private val TAG_REGEX = Regex("""<[^>]+>""")
private val WHITESPACE_REGEX = Regex("""\s+""")

private fun parseHtmlForReader(html: String, baseUrl: String): ParsedHtmlPage {
    val title = TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
        ?.let { decodeEntities(TAG_REGEX.replace(it, "")).replace(WHITESPACE_REGEX, " ").trim() }
        ?.takeIf { it.isNotEmpty() }

    val cleaned = STRIP_NOISE_REGEX.replace(html, "")
    val blocks = mutableListOf<HtmlBlock>()
    val links = mutableListOf<PageLink>()
    val seenLinks = HashSet<String>()

    for (match in BLOCK_REGEX.findAll(cleaned)) {
        val tag = match.groupValues[1].lowercase()
        val attrs = match.groupValues[2]
        val inner = match.groupValues[3]
        when {
            tag.startsWith("h") -> {
                val text = cleanInlineText(inner)
                if (text.isNotEmpty()) blocks.add(HtmlBlock.Heading(tag.substring(1).toIntOrNull() ?: 2, text))
            }
            tag == "pre" -> {
                val text = decodeEntities(TAG_REGEX.replace(inner, "")).trim('\n', '\r')
                if (text.isNotBlank()) blocks.add(HtmlBlock.Code(text))
            }
            tag == "li" -> {
                val text = cleanInlineText(inner)
                if (text.isNotEmpty()) blocks.add(HtmlBlock.Bullet(text))
            }
            tag == "p" -> {
                val text = cleanInlineText(inner)
                if (text.isNotEmpty()) blocks.add(HtmlBlock.Paragraph(text))
                collectLinks(inner, baseUrl, links, seenLinks, blocks)
            }
            tag == "a" -> {
                val hrefRaw = extractHref(attrs) ?: continue
                val resolved = resolveUrl(baseUrl, hrefRaw) ?: continue
                val label = cleanInlineText(inner).ifEmpty { resolved }
                if (seenLinks.add(resolved)) {
                    links.add(PageLink(label, resolved))
                    blocks.add(HtmlBlock.LinkRow(label, resolved))
                }
            }
        }
        if (blocks.size >= 400) break
    }

    if (blocks.isEmpty()) {
        val fallbackText = cleanInlineText(cleaned)
        if (fallbackText.isNotEmpty()) {
            blocks.add(HtmlBlock.Paragraph(fallbackText.take(16_000)))
        }
    }
    return ParsedHtmlPage(title = title, blocks = blocks, links = links)
}

private fun collectLinks(
    fragment: String,
    baseUrl: String,
    links: MutableList<PageLink>,
    seen: MutableSet<String>,
    blocks: MutableList<HtmlBlock>,
) {
    val anchorRegex = Regex("""<a\b([^>]*)>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    for (m in anchorRegex.findAll(fragment)) {
        val hrefRaw = extractHref(m.groupValues[1]) ?: continue
        val resolved = resolveUrl(baseUrl, hrefRaw) ?: continue
        val label = cleanInlineText(m.groupValues[2]).ifEmpty { resolved }
        if (seen.add(resolved)) {
            links.add(PageLink(label, resolved))
            blocks.add(HtmlBlock.LinkRow("→ $label", resolved))
        }
    }
}

private fun extractHref(attrs: String): String? {
    val m = HREF_REGEX.find(attrs) ?: return null
    val raw = m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.groupValues[3] } }
    return decodeEntities(raw).trim().takeIf { it.isNotEmpty() && !it.startsWith("#") }
}

private fun resolveUrl(baseUrl: String, href: String): String? = runCatching {
    val resolved = URI(baseUrl).resolve(href).toString()
    if (resolved.startsWith("http://", ignoreCase = true) || resolved.startsWith("https://", ignoreCase = true)) {
        resolved
    } else {
        null
    }
}.getOrNull()

private fun cleanInlineText(raw: String): String =
    decodeEntities(TAG_REGEX.replace(raw, " ")).replace(WHITESPACE_REGEX, " ").trim()

private fun decodeEntities(text: String): String = text
    .replace("&nbsp;", " ")
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&apos;", "'")

private fun parseCharset(contentType: String): Charset {
    val match = Regex("""charset\s*=\s*"?([^";\s]+)"?""", RegexOption.IGNORE_CASE).find(contentType)
    val name = match?.groupValues?.getOrNull(1) ?: return Charsets.UTF_8
    return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
}

private fun looksLikeHtml(bytes: ByteArray): Boolean {
    val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8).trimStart().lowercase()
    return head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head") || head.startsWith("<body")
}
