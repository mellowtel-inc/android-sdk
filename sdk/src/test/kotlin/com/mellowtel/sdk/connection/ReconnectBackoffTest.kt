package com.mellowtel.sdk.connection

import org.junit.Assert.assertEquals
import org.junit.Test

class ReconnectBackoffTest {

    @Test
    fun `wait doubles from 5 seconds`() {
        assertEquals(5_000L, WebSocketManager.reconnectDelayMs(1))
        assertEquals(10_000L, WebSocketManager.reconnectDelayMs(2))
        assertEquals(20_000L, WebSocketManager.reconnectDelayMs(3))
        assertEquals(160_000L, WebSocketManager.reconnectDelayMs(6))
    }

    @Test
    fun `wait is capped at 5 minutes and never gives up`() {
        assertEquals(300_000L, WebSocketManager.reconnectDelayMs(7))
        assertEquals(300_000L, WebSocketManager.reconnectDelayMs(1_000))
        assertEquals(300_000L, WebSocketManager.reconnectDelayMs(Int.MAX_VALUE))
    }
}
