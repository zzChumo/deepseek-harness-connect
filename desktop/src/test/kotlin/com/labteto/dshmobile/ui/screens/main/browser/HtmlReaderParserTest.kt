package com.labteto.dshmobile.ui.screens.main.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class HtmlReaderParserTest {

    @Test
    fun `parseHtmlForReader strips scripts and extracts title, headings, blocks, and resolved links`() {
        val html = """
            <!doctype html>
            <html>
              <head>
                <title>Docs &amp; Guide &#x4E2D;</title>
                <style>body { color: red; }</style>
                <script>alert("ignore me")</script>
              </head>
              <body>
                <h1>Welcome &#65;</h1>
                <p>See <a href="/docs/intro">Intro</a> and <a href="javascript:void(0)">bad</a>.</p>
                <li>Item one</li>
                <pre>val x = 1 &lt; 2</pre>
              </body>
            </html>
        """.trimIndent()

        val parsed = HtmlReaderParser.parseHtmlForReader(html, "https://example.com/app/index.html")
        assertEquals("Docs & Guide 中", parsed.title)
        assertTrue(parsed.blocks.any { it == HtmlBlock.Heading(1, "Welcome A") })
        assertTrue(parsed.blocks.any { it == HtmlBlock.Bullet("Item one") })
        assertTrue(parsed.blocks.any { it == HtmlBlock.Code("val x = 1 < 2") })
        assertEquals(listOf(PageLink("Intro", "https://example.com/docs/intro")), parsed.links)
    }

    @Test
    fun `decodeEntities supports named, decimal, and hex numeric references`() {
        assertEquals("A & B < C > \"D\" 'E' 中", HtmlReaderParser.decodeEntities("&#65; &amp; B &lt; C &gt; &quot;D&quot; &#39;E&#39; &#x4E2D;"))
    }

    @Test
    fun `parseCharset handles quoted values and defaults to UTF-8`() {
        assertEquals(StandardCharsets.ISO_8859_1, HtmlReaderParser.parseCharset("text/html; charset=\"ISO-8859-1\""))
        assertEquals(StandardCharsets.UTF_8, HtmlReaderParser.parseCharset("text/html; charset=bogus-charset"))
        assertEquals(StandardCharsets.UTF_8, HtmlReaderParser.parseCharset("text/plain"))
    }

    @Test
    fun `resolveUrl rejects non-http schemes and looksLikeHtml detects doctype`() {
        assertEquals("https://example.com/a/b", HtmlReaderParser.resolveUrl("https://example.com/a/c", "b"))
        assertNull(HtmlReaderParser.resolveUrl("https://example.com/", "javascript:alert(1)"))
        assertTrue(HtmlReaderParser.looksLikeHtml("  <!DOCTYPE html><html></html>".toByteArray()))
        assertFalse(HtmlReaderParser.looksLikeHtml("{\"ok\":true}".toByteArray()))
    }
}
