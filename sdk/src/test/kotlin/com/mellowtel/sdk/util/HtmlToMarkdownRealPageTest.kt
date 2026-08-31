package com.mellowtel.sdk.util

import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Benchmarks the converter against a real captured page when one is available locally.
 *
 * The fixture is not committed (it is ~1.9 MB); the test skips when absent. It exists because the
 * synthetic documents in [HtmlToMarkdownTest] did not resemble the page that actually broke the
 * SDK in production: en.wikipedia.org/wiki/Alexander_the_Great.
 */
@RunWith(RobolectricTestRunner::class)
class HtmlToMarkdownRealPageTest {

    @Test(timeout = 60_000)
    fun `converts a real 1_9MB wikipedia article in reasonable time`() {
        // Point MELLOWTEL_FIXTURE at a saved page to run this locally.
        val fixture = File(System.getenv("MELLOWTEL_FIXTURE") ?: "/tmp/wiki_fixture.html")
        assumeTrue("fixture not present; skipping", fixture.exists())

        val html = fixture.readText()
        assertTrue("fixture should be large", html.length > 1_000_000)

        val start = System.currentTimeMillis()
        val md = HtmlToMarkdown.convert(html)
        val elapsed = System.currentTimeMillis() - start

        println("REAL PAGE: ${html.length} chars HTML -> ${md.length} chars Markdown in ${elapsed}ms")
        assertTrue("conversion took ${elapsed}ms", elapsed < 15_000)
        assertTrue("expected article content", md.contains("Alexander"))
    }
}
