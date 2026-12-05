package com.mellowtel.sdk.engine

import com.mellowtel.sdk.engine.ContentExtractor.Companion.waitDurationMs
import com.mellowtel.sdk.engine.ContentExtractor.Companion.waitTimeoutMs
import org.junit.Assert.assertEquals
import org.junit.Test

class WaitActionTest {

    @Test
    fun `plain wait uses milliseconds`() {
        assertEquals(3000L, waitDurationMs(mapOf("type" to "wait", "milliseconds" to 3000)))
    }

    @Test
    fun `gson doubles are accepted`() {
        // Gson parses JSON numbers inside Map<String, Any> as Double.
        assertEquals(1500L, waitDurationMs(mapOf("type" to "wait", "milliseconds" to 1500.0)))
    }

    @Test
    fun `missing or bad milliseconds waits zero`() {
        assertEquals(0L, waitDurationMs(mapOf("type" to "wait")))
        assertEquals(0L, waitDurationMs(mapOf("type" to "wait", "milliseconds" to "soon")))
        assertEquals(0L, waitDurationMs(mapOf("type" to "wait", "milliseconds" to -5)))
    }

    @Test
    fun `wait is capped`() {
        assertEquals(ContentExtractor.MAX_WAIT_MS, waitDurationMs(mapOf("milliseconds" to 600_000)))
    }

    @Test
    fun `selector wait timeout defaults and caps`() {
        assertEquals(ContentExtractor.DEFAULT_WAIT_TIMEOUT_MS, waitTimeoutMs(mapOf("selector" to "#a")))
        assertEquals(4000L, waitTimeoutMs(mapOf("selector" to "#a", "timeoutMs" to 4000.0)))
        assertEquals(ContentExtractor.MAX_WAIT_MS, waitTimeoutMs(mapOf("selector" to "#a", "timeoutMs" to 999_999)))
    }
}
