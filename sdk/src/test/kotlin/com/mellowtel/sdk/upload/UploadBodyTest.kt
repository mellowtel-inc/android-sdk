package com.mellowtel.sdk.upload

import com.mellowtel.sdk.engine.ActionResult
import com.mellowtel.sdk.engine.ContentExtractor
import com.mellowtel.sdk.engine.CrawlResult
import com.mellowtel.sdk.engine.DataRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The upload must carry the same fields as Electron's saveCrawl. */
class UploadBodyTest {

    private val job = DataRequest.fromJson(
        """{"url":"https://example.com","recordID":"r1","orgId":"o","saveHtml":true,"saveMarkdown":true,
           "fastLane":false,"htmlTransformer":"md","custom":"kept"}"""
    )

    private fun body(result: CrawlResult.Success) = ResultUploader.buildCrawlBody(job, result, "mllwtl_x_y")

    @Test
    fun `has every Electron saveCrawl field`() {
        val b = body(CrawlResult.Success("<html></html>", "md", ""))
        listOf(
            "recordID", "fastLane", "url", "htmlTransformer", "orgId", "saveText", "node_identifier",
            "BATCH_execution", "batch_id", "final_url", "website_unreachable", "statusCode",
            "requestMessageInfo", "saveHtml", "saveMarkdown", "cereal_result", "file_name_bytes",
            "actionResults", "actionsFailed", "content", "markDown"
        ).forEach { assertTrue("missing $it", b.has(it)) }
    }

    @Test
    fun `echoes the job and its options`() {
        val b = body(CrawlResult.Success("<html></html>", "", ""))
        assertFalse(b.get("fastLane").asBoolean)
        assertEquals("md", b.get("htmlTransformer").asString)
        assertEquals("kept", b.getAsJsonObject("requestMessageInfo").get("custom").asString)
        assertEquals("""{"data":{},"success":true}""", b.get("cereal_result").asString)
    }

    @Test
    fun `status code and final url come from the result`() {
        val b = body(CrawlResult.Success("x", "", "", statusCode = 404, finalUrl = "https://example.com/moved"))
        assertEquals(404, b.get("statusCode").asInt)
        assertEquals("https://example.com/moved", b.get("final_url").asString)
        assertEquals("https://example.com", body(CrawlResult.Success("x", "", "")).get("final_url").asString)
    }

    @Test
    fun `actionsFailed is true only for failed or timed out steps`() {
        val ok = ActionResult(0, "click", "ok", 10)
        val bad = ActionResult(1, "screenshot", "failed", 0, reason = ContentExtractor.UNSUPPORTED)
        val slow = ActionResult(2, "wait", "timeout", 8000, reason = "wait_condition")

        assertFalse(body(CrawlResult.Success("x", "", "", listOf(ok))).get("actionsFailed").asBoolean)
        val b = body(CrawlResult.Success("x", "", "", listOf(ok, bad, slow)))
        assertTrue(b.get("actionsFailed").asBoolean)
        val first = b.getAsJsonArray("actionResults")[1].asJsonObject
        assertEquals("screenshot", first.get("type").asString)
        assertEquals("unsupported_on_android", first.get("reason").asString)
        assertNull(b.getAsJsonArray("actionResults")[0].asJsonObject.get("reason"))
    }

    @Test
    fun `script outcome`() {
        assertNull(ContentExtractor.scriptOutcome("ok"))
        assertNull(ContentExtractor.scriptOutcome(""))
        assertEquals("not_found", ContentExtractor.scriptOutcome("not_found"))
    }
}
