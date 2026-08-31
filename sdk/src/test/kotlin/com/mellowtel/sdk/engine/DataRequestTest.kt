package com.mellowtel.sdk.engine

import com.mellowtel.sdk.constants.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DataRequestTest {

    @Test
    fun `parses the required fields`() {
        val json = """
            {"url":"https://example.com","recordID":"rec_1","orgId":"org_9"}
        """.trimIndent()

        val request = DataRequest.fromJson(json)

        assertEquals("https://example.com", request.url)
        assertEquals("rec_1", request.recordID)
        assertEquals("org_9", request.orgId)
    }

    @Test
    fun `applies defaults for missing optional fields`() {
        val request = DataRequest.fromJson("""{"url":"https://a.com","recordID":"r"}""")

        assertFalse(request.saveHtml)
        assertTrue(request.saveMarkdown)
        assertFalse(request.saveText)
        assertFalse(request.parserJob)
        assertEquals(1, request.waitBeforeScraping)
        assertEquals("default", request.removeCSSselectors)
        assertEquals("GET_NORMAL", request.method)
        assertEquals(Constants.SAVE_ENDPOINT, request.saveHtmlEndpoint)
        assertEquals(1024, request.screenWidth)
        assertEquals(768, request.screenHeight)
        assertTrue(request.actions.isEmpty())
        assertNull(request.methodHeaders)
        assertNull(request.methodEndpoint)
        assertNull(request.batchId)
    }

    @Test
    fun `strips the px suffix from screen dimensions`() {
        val json = """
            {"url":"https://a.com","recordID":"r","screen_width":"1440px","screen_height":"900px"}
        """.trimIndent()

        val request = DataRequest.fromJson(json)

        assertEquals(1440, request.screenWidth)
        assertEquals(900, request.screenHeight)
    }

    @Test
    fun `accepts numeric screen dimensions`() {
        val json = """{"url":"https://a.com","recordID":"r","screen_width":1280,"screen_height":720}"""

        val request = DataRequest.fromJson(json)

        assertEquals(1280, request.screenWidth)
        assertEquals(720, request.screenHeight)
    }

    @Test
    fun `parses actions delivered as a JSON string`() {
        val json = """
            {"url":"https://a.com","recordID":"r",
             "actions":"[{\"type\":\"click\",\"selector\":\"#go\"},{\"type\":\"scroll\"}]"}
        """.trimIndent()

        val request = DataRequest.fromJson(json)

        assertEquals(2, request.actions.size)
        assertEquals("click", request.actions[0]["type"])
        assertEquals("#go", request.actions[0]["selector"])
        assertEquals("scroll", request.actions[1]["type"])
    }

    @Test
    fun `parses method headers delivered as a JSON string`() {
        val json = """
            {"url":"https://a.com","recordID":"r",
             "method":"POST_NORMAL","method_endpoint":"https://api.a.com/v1",
             "method_payload":"{\"q\":1}",
             "method_headers":"{\"Content-Type\":\"application/json\",\"X-Key\":\"abc\"}"}
        """.trimIndent()

        val request = DataRequest.fromJson(json)

        assertEquals("https://api.a.com/v1", request.methodEndpoint)
        assertEquals("""{"q":1}""", request.methodPayload)
        assertEquals("application/json", request.methodHeaders?.get("Content-Type"))
        assertEquals("abc", request.methodHeaders?.get("X-Key"))
    }

    @Test
    fun `sentinel header and payload values become null`() {
        val json = """
            {"url":"https://a.com","recordID":"r",
             "method_headers":"no_headers","method_payload":"no_payload"}
        """.trimIndent()

        val request = DataRequest.fromJson(json)

        assertNull(request.methodHeaders)
        assertNull(request.methodPayload)
    }

    @Test
    fun `parses class names delivered as a JSON string`() {
        val json = """
            {"url":"https://a.com","recordID":"r","classNamesToBeRemoved":"[\"ad\",\"promo\"]"}
        """.trimIndent()

        val request = DataRequest.fromJson(json)

        assertEquals(listOf("ad", "promo"), request.classNamesToBeRemoved)
    }

    @Test
    fun `malformed structured fields fall back to empty rather than throwing`() {
        val json = """
            {"url":"https://a.com","recordID":"r","actions":"not json at all"}
        """.trimIndent()

        val request = DataRequest.fromJson(json)

        assertTrue(request.actions.isEmpty())
    }

    @Test
    fun `reads batch fields`() {
        val json = """
            {"url":"https://a.com","recordID":"r","BATCH_execution":true,"batch_id":"batch_7"}
        """.trimIndent()

        val request = DataRequest.fromJson(json)

        assertTrue(request.batchExecution)
        assertEquals("batch_7", request.batchId)
    }

    @Test
    fun `honours a custom save endpoint and parser job flag`() {
        val json = """
            {"url":"https://a.com","recordID":"r","parser_job":true,
             "save_html_endpoint":"https://custom.mellow.tel/"}
        """.trimIndent()

        val request = DataRequest.fromJson(json)

        assertTrue(request.parserJob)
        assertEquals("https://custom.mellow.tel/", request.saveHtmlEndpoint)
    }
}
