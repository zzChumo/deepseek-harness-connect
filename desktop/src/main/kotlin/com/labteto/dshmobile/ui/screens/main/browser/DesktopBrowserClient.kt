package com.labteto.dshmobile.ui.screens.main.browser

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.HostConfig
import com.labteto.dshmobile.core.browser.AddressInput
import com.labteto.dshmobile.core.browser.BrowserConnection
import com.labteto.dshmobile.core.browser.BrowserReach
import com.labteto.dshmobile.core.browser.browserConnectionOf
import com.labteto.dshmobile.core.browser.browserReach
import com.labteto.dshmobile.core.browser.parseBrowserAddress
import com.labteto.dshmobile.desktop.DesktopRuntime
import java.awt.Desktop
import java.io.ByteArrayOutputStream
import java.net.IDN
import java.net.URI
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

internal fun connectionNote(connection: BrowserConnection): Int? = when (connection) {
    BrowserConnection.ThisDevice -> R.string.browser_note_this_device
    BrowserConnection.LocalNetwork -> R.string.browser_note_lan
    BrowserConnection.Relay -> R.string.browser_note_relay
    BrowserConnection.Offline -> null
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

    fun load(url: String) = navigateTo(url, recordHistory = true)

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
                val out = ByteArrayOutputStream()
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

            val charset = HtmlReaderParser.parseCharset(rawContentType)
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
                mime.contains("html") || mime.contains("xhtml") || (mime.isEmpty() && HtmlReaderParser.looksLikeHtml(bytes)) -> {
                    val html = String(bytes, charset)
                    val parsed = HtmlReaderParser.parseHtmlForReader(html, finalUrl)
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
