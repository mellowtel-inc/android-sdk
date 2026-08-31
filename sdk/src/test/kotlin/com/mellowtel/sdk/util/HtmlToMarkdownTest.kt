package com.mellowtel.sdk.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HtmlToMarkdownTest {

    @Test
    fun `converts the common block and inline elements`() {
        val html = """
            <h1>Title</h1><p>Some <strong>bold</strong> and <em>italic</em> text.</p>
            <a href="https://example.com">Learn more</a><code>x = 1</code>
        """.trimIndent()

        val md = HtmlToMarkdown.convert(html)

        assertTrue(md.contains("# Title"))
        assertTrue(md.contains("**bold**"))
        assertTrue(md.contains("*italic*"))
        assertTrue(md.contains("[Learn more](https://example.com)"))
        assertTrue(md.contains("`x = 1`"))
    }

    @Test
    fun `nests list items by depth`() {
        val html = "<ul><li>one</li><li>two<ul><li>nested</li></ul></li></ul>"

        val md = HtmlToMarkdown.convert(html)

        assertTrue(md.contains("* one"))
        assertTrue(md.contains("* two"))
        assertTrue("expected an indented nested item, got:\n$md", md.contains("  * nested"))
    }

    /**
     * Regression: convertLists used to call substring(i) per character, which is quadratic. A real
     * Wikipedia page (~500 KB) never finished converting, the job's withTimeout could not interrupt
     * a tight CPU loop, and the node wedged permanently with no error logged.
     */
    @Test(timeout = 20_000)
    fun `converts a large list-heavy document quickly`() {
        val sb = StringBuilder()
        sb.append("<html><body><h1>Big</h1><ul>")
        repeat(20_000) { i ->
            sb.append("<li>item $i with <a href=\"https://example.com/$i\">a link</a></li>")
        }
        sb.append("</ul>")
        repeat(2_000) { sb.append("<p>Paragraph $it with some filler text to add bulk.</p>") }
        sb.append("</body></html>")
        val html = sb.toString()
        assertTrue("test doc should be substantial", html.length > 500_000)

        val start = System.currentTimeMillis()
        val md = HtmlToMarkdown.convert(html)
        val elapsed = System.currentTimeMillis() - start

        assertTrue("conversion took ${elapsed}ms for ${html.length} chars", elapsed < 10_000)
        assertTrue(md.contains("* item 0"))
        assertTrue(md.contains("* item 19999"))
    }

    @Test
    fun `truncates absurdly large input instead of chewing on it`() {
        val html = "<p>" + "x".repeat(HtmlToMarkdown.MAX_INPUT_CHARS + 100_000) + "</p>"

        val md = HtmlToMarkdown.convert(html)

        assertTrue(md.length <= HtmlToMarkdown.MAX_INPUT_CHARS)
    }

    @Test
    fun `strips script and style content`() {
        val html = "<p>keep</p><script>var secret = 1;</script><style>.a{color:red}</style>"

        val md = HtmlToMarkdown.convert(html)

        assertTrue(md.contains("keep"))
        assertTrue(!md.contains("secret"))
        assertTrue(!md.contains("color:red"))
    }

    @Test
    fun `decodes entities`() {
        assertEquals("a & b < c", HtmlToMarkdown.convert("<p>a &amp; b &lt; c</p>"))
    }
}
