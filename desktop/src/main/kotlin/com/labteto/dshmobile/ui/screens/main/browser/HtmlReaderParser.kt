package com.labteto.dshmobile.ui.screens.main.browser

import java.net.URI
import java.nio.charset.Charset

internal data class PageLink(val label: String, val href: String)

internal sealed interface HtmlBlock {
    data class Heading(val level: Int, val text: String) : HtmlBlock
    data class Paragraph(val text: String) : HtmlBlock
    data class Bullet(val text: String) : HtmlBlock
    data class Code(val text: String) : HtmlBlock
    data class LinkRow(val label: String, val href: String) : HtmlBlock
}

internal data class ParsedHtmlPage(
    val title: String?,
    val blocks: List<HtmlBlock>,
    val links: List<PageLink>,
)

/**
 * Pure-JVM lightweight HTML-to-reader-block parser, entity decoder (named + numeric decimal/hex),
 * charset extractor, and URL resolver for the desktop in-app browser.
 */
internal object HtmlReaderParser {

    private val TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val STRIP_NOISE_REGEX = Regex(
        """<(script|style|noscript|template|svg)[^>]*>.*?</\1>|<!--.*?-->""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val BLOCK_REGEX = Regex(
        """<(h[1-6]|p|li|pre|a)\b([^>]*)>(.*?)</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val ANCHOR_REGEX = Regex("""<a\b([^>]*)>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HREF_REGEX = Regex("""href\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE)
    private val TAG_REGEX = Regex("""<[^>]+>""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val CHARSET_REGEX = Regex("""charset\s*=\s*"?([^";\s]+)"?""", RegexOption.IGNORE_CASE)
    private val NUMERIC_ENTITY_REGEX = Regex("""&#(x[0-9a-fA-F]+|\d+);""")

    fun parseHtmlForReader(html: String, baseUrl: String): ParsedHtmlPage {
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
        for (m in ANCHOR_REGEX.findAll(fragment)) {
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

    fun resolveUrl(baseUrl: String, href: String): String? = runCatching {
        val resolved = URI(baseUrl).resolve(href).toString()
        if (resolved.startsWith("http://", ignoreCase = true) || resolved.startsWith("https://", ignoreCase = true)) {
            resolved
        } else {
            null
        }
    }.getOrNull()

    private fun cleanInlineText(raw: String): String =
        decodeEntities(TAG_REGEX.replace(raw, " ")).replace(WHITESPACE_REGEX, " ").trim()

    fun decodeEntities(text: String): String {
        val numericDecoded = NUMERIC_ENTITY_REGEX.replace(text) { match ->
            val token = match.groupValues[1]
            val codePoint = if (token.startsWith("x", ignoreCase = true)) {
                token.substring(1).toIntOrNull(16)
            } else {
                token.toIntOrNull(10)
            }
            if (codePoint != null && Character.isValidCodePoint(codePoint) && codePoint != 0) {
                String(Character.toChars(codePoint))
            } else {
                match.value
            }
        }
        return numericDecoded
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
    }

    fun parseCharset(contentType: String): Charset {
        val match = CHARSET_REGEX.find(contentType)
        val name = match?.groupValues?.getOrNull(1) ?: return Charsets.UTF_8
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }

    fun looksLikeHtml(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8).trimStart().lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head") || head.startsWith("<body")
    }
}
