package com.labteto.dshmobile.ui.screens.main.preview

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.res.stringResource
import com.labteto.dshmobile.R
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.ui.components.FeatherIcons
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.theme.DsSpacing
import org.jetbrains.skia.Data
import org.jetbrains.skia.Rect
import org.jetbrains.skia.svg.SVGDOM
import org.jetbrains.skia.svg.SVGLengthContext
import org.jetbrains.skia.svg.SVGLengthUnit

/**
 * Desktop fallback for [SandboxedWebView]: renders SVG documents directly via Skia [SVGDOM], and
 * falls back to a notice card for HTML pages (where users can switch to the Source tab).
 */
@Composable
internal fun SandboxedWebView(
    store: SessionStore,
    key: ComposerKey,
    documentPath: String,
    html: String,
    mime: String,
    modifier: Modifier = Modifier,
    zoomable: Boolean = false,
    onLink: ((String) -> Unit)? = null,
    webImages: Boolean = false,
    backgroundColor: Int? = null,
) {
    val isSvgCandidate = mime.contains("svg", ignoreCase = true) ||
        documentPath.endsWith(".svg", ignoreCase = true) ||
        looksLikeSvgDocument(html)
    val svgDom = remember(documentPath, html, isSvgCandidate) {
        if (!isSvgCandidate) null
        else extractSvgMarkup(html)?.let { markup ->
            runCatching {
                Data.makeFromBytes(markup.toByteArray(Charsets.UTF_8)).use { data ->
                    SVGDOM(data)
                }
            }.getOrNull()
        }
    }
    DisposableEffect(svgDom) {
        onDispose { runCatching { svgDom?.close() } }
    }
    if (svgDom != null) {
        Canvas(modifier.fillMaxSize().padding(DsSpacing.small).clipToBounds()) {
            if (size.width <= 0f || size.height <= 0f) return@Canvas
            drawIntoCanvas { canvas ->
                val native = canvas.skiaCanvas
                native.save()
                native.clipRect(Rect.makeWH(size.width, size.height))
                val root = svgDom.root
                val fixedSize = root?.let { r ->
                    val wLen = r.width
                    val hLen = r.height
                    val hasFixedW = wLen.unit != SVGLengthUnit.PERCENTAGE && wLen.value > 0f
                    val hasFixedH = hLen.unit != SVGLengthUnit.PERCENTAGE && hLen.value > 0f
                    if (hasFixedW && hasFixedH) {
                        val ctx = SVGLengthContext(size.width, size.height)
                        val resolved = r.getIntrinsicSize(ctx)
                        if (resolved.x > 0f && resolved.y > 0f) resolved.x to resolved.y else null
                    } else {
                        null
                    }
                }
                if (fixedSize != null) {
                    val scale = minOf(size.width / fixedSize.first, size.height / fixedSize.second)
                    val dx = (size.width - fixedSize.first * scale) / 2f
                    val dy = (size.height - fixedSize.second * scale) / 2f
                    native.translate(dx, dy)
                    native.scale(scale, scale)
                } else {
                    svgDom.setContainerSize(size.width, size.height)
                }
                svgDom.render(native)
                native.restore()
            }
        }
        return
    }
    NoticeCard(
        icon = FeatherIcons.Code,
        title = stringResource(R.string.preview_cant_show_title),
        body = documentPath.substringAfterLast('/').substringAfterLast('\\'),
        modifier = modifier,
    )
}

private fun looksLikeSvgDocument(html: String): Boolean {
    val trimmed = html.trimStart()
    return trimmed.startsWith("<svg", ignoreCase = true) ||
        (trimmed.startsWith("<?xml", ignoreCase = true) && trimmed.contains("<svg", ignoreCase = true))
}

private fun extractSvgMarkup(html: String): String? {
    val start = html.indexOf("<svg", ignoreCase = true)
    val end = html.lastIndexOf("</svg>", ignoreCase = true)
    if (start < 0 || end < start) return null
    return html.substring(start, end + "</svg>".length)
}
