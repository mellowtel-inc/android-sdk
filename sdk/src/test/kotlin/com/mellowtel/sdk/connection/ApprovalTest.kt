package com.mellowtel.sdk.connection

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mellowtel.sdk.connection.ApprovalClient.Decision
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.constants.Endpoints
import com.mellowtel.sdk.storage.StorageHelper
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class ApprovalTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private var time = 1_000_000_000L
    private lateinit var client: ApprovalClient
    private val manager = WebSocketManager.getInstance()

    @Before
    fun setUp() {
        server.start()
        StorageHelper(context).remove(Constants.PREF_APPROVAL_NODE)
        Endpoints.clearOverrides(context)
        client = ApprovalClient(server.url("/approval").toString()) { time }
    }

    @After
    fun tearDown() {
        manager.destroy()
        manager.approval = ApprovalClient()
        server.shutdown()
    }

    private fun answer(body: String, code: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private fun waitFor(what: String, condition: () -> Boolean) {
        repeat(100) { if (condition()) return else Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what, state=${manager.getState()}")
    }

    @Test
    fun `websocket sends the same details as the other SDKs except ws_client`() {
        val raw = manager.socketUrl(context, "mllwtl_a&b_1", 100)
        assertTrue(raw.startsWith(Constants.WS_URL + "?"))
        val url = raw.replaceFirst("wss://", "https://").toHttpUrl()
        assertEquals("mllwtl_a&b_1", url.queryParameter("device_id"))
        assertEquals(Constants.VERSION, url.queryParameter("version"))
        assertEquals(context.packageName, url.queryParameter("plugin_id"))
        assertEquals("100", url.queryParameter("speed_download"))
        assertEquals("android", url.queryParameter("platform"))
        assertEquals("android", url.queryParameter("manifest_version"))
        assertEquals(null, url.queryParameter("ws_client"))
    }

    @Test
    fun `sends the same parameters as the other SDKs`() {
        val url = client.url(context, "mllwtl_a&b_1")
        assertEquals("mllwtl_a&b_1", url.queryParameter("device_id"))
        assertEquals(context.packageName, url.queryParameter("plugin_id"))
        assertEquals(Constants.VERSION, url.queryParameter("version"))
        assertEquals("android", url.queryParameter("platform"))
        assertEquals("android", url.queryParameter("manifest_version"))
        assertEquals("new_ws", url.queryParameter("ws_client"))
    }

    @Test
    fun `keeps an answer for 30 minutes`() {
        answer("""{"approval":false}""")
        answer("""{"approval":true}""")

        assertEquals(Decision.DENIED, client.check(context, "n"))
        time += Constants.APPROVAL_VALID_MS - 1
        assertEquals(Decision.DENIED, client.check(context, "n"))
        assertEquals(1, server.requestCount)
        time += 1
        assertEquals(Decision.APPROVED, client.check(context, "n"))
    }

    @Test
    fun `another node id asks again`() {
        answer("""{"approval":true}""")
        answer("""{"approval":false}""")
        assertEquals(Decision.APPROVED, client.check(context, "a"))
        assertEquals(Decision.DENIED, client.check(context, "b"))
    }

    @Test
    fun `errors are not answers`() {
        answer("oops", 500)
        answer("not json")
        answer("""{"approval":true}""")
        assertEquals(Decision.FAILED, client.check(context, "n"))
        assertEquals(Decision.FAILED, client.check(context, "n"))
        assertEquals(Decision.APPROVED, client.check(context, "n"))
    }

    @Test
    fun `anything but true is a no`() {
        answer("""{"approval":"true"}""")
        assertEquals(Decision.DENIED, client.check(context, "n"))
    }

    @Test
    fun `a denied node does not connect`() {
        answer("""{"approval":false}""")
        manager.approval = client
        manager.initialize(context, "n")
        waitFor("denial") { manager.getState() == ConnectionState.DISCONNECTED }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a failed check is retried`() {
        answer("down", 503)
        manager.approval = client
        manager.initialize(context, "n")
        waitFor("retry") { manager.getState() == ConnectionState.RECONNECTING }
    }

    @Test
    fun `stopping during the check cancels the connection`() {
        server.enqueue(MockResponse().setBody("""{"approval":true}""").setBodyDelay(500, TimeUnit.MILLISECONDS))
        manager.approval = client
        val states = mutableListOf<ConnectionState>()
        manager.initialize(context, "n")
        server.takeRequest()
        manager.destroy()
        manager.onConnectionStateChanged = { states += it }
        Thread.sleep(1_000)
        assertEquals(ConnectionState.DISCONNECTED, manager.getState())
        assertTrue("unexpected: $states", states.isEmpty())
    }
}
