package com.mellowtel.sdk.upload

import com.mellowtel.sdk.engine.CrawlResult
import com.mellowtel.sdk.engine.DataRequest
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ResultUploaderRetryTest {

    private lateinit var server: MockWebServer
    private val uploader = ResultUploader(retryDelaysMs = listOf(10L, 10L), allowPrivate = { true })
    private val request = DataRequest(url = "https://example.com", recordID = "rec-1", saveHtml = true)
    private val result = CrawlResult.Success(html = "<html></html>", markdown = "", text = "")

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun upload() = runBlocking {
        uploader.saveCrawl(request, result, "mllwtl_test_abc", server.url("/save").toString())
    }

    @Test
    fun `first attempt succeeds`() {
        server.enqueue(MockResponse().setResponseCode(200))
        assertTrue(upload())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `server errors are retried until success`() {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200))
        assertTrue(upload())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `network drop is retried`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setResponseCode(200))
        assertTrue(upload())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `gives up after the last retry`() {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(502)) }
        assertFalse(upload())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `client errors are not retried`() {
        server.enqueue(MockResponse().setResponseCode(400))
        assertFalse(upload())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `retryable codes`() {
        assertTrue(ResultUploader.isRetryable(408))
        assertTrue(ResultUploader.isRetryable(429))
        assertTrue(ResultUploader.isRetryable(500))
        assertFalse(ResultUploader.isRetryable(400))
        assertFalse(ResultUploader.isRetryable(404))
    }
}
