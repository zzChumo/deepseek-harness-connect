package com.labteto.dshmobile.ui.screens.main.preview

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.res.stringResource
import com.labteto.dshmobile.R
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.ui.components.FeatherIcons
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.theme.DsSpacing
import org.jetbrains.skia.Data
import org.jetbrains.skia.svg.SVGDOM
import org.jetbrains.skia.svg.SVGLengthContext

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
    val svgDom = remember(documentPath, html) {
        if (!documentPath.endsWith(".svg", ignoreCase = true)) null
        else extractSvgMarkup(html)?.let { markup ->
            runCatching { SVGDOM(Data.makeFromBytes(markup.toByteArray(Charsets.UTF_8))) }.getOrNull()
        }
    }
    if (svgDom != null) {
        Canvas(modifier.fillMaxSize().padding(DsSpacing.small)) {
            drawIntoCanvas { canvas ->
                val native = canvas.skiaCanvas
                native.save()
                val intrinsic = svgDom.root?.let { root ->
                    val w = root.width.value
                    val h = root.height.value
                    if (w > 0f && h > 0f) w to h else null
                }
                if (intrinsic != null) {
                    val scale = minOf(size.width / intrinsic.first, size.height / intrinsic.second)
                    val dx = (size.width - intrinsic.first * scale) / 2f
                    val dy = (size.height - intrinsic.second * scale) / 2f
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

private fun extractSvgMarkup(html: String): String? {
    val start = html.indexOf("<svg", ignoreCase = true)
    val end = html.lastIndexOf("</svg>", ignoreCase = true)
    if (start < 0 || end < start) return null
    return html.substring(start, end + "</svg>".length)
}
