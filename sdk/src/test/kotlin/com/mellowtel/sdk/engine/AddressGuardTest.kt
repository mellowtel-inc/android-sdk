package com.mellowtel.sdk.engine

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AddressGuardTest {

    @Test
    fun `private hosts are blocked`() {
        listOf(
            "localhost", "LOCALHOST", "localhost.", "app.localhost", "printer.local", "router", "", null,
            "127.0.0.1", "10.0.0.1", "0.0.0.0", "172.16.0.1", "172.31.255.255", "192.168.1.1",
            "169.254.169.254", "100.64.0.1", "224.0.0.1", "255.255.255.255", "999.1.1.1", "2130706433",
            "[::1]", "::", "fe80::1", "fe80::1%wlan0", "fd12:3456::1", "fec0::1", "ff02::1",
            "::ffff:192.168.1.1", "::127.0.0.1", "64:ff9b::10.0.0.1", "2002:c0a8:0101::1"
        ).forEach { assertTrue("should block $it", AddressGuard.isBlockedName(it)) }
    }

    @Test
    fun `public hosts are allowed`() {
        listOf(
            "example.com", "www.bbc.co.uk", "example.com.", "10.example.com", "localhost.example.com",
            "8.8.8.8", "172.15.0.1", "172.32.0.1", "192.167.1.1", "100.63.0.1", "100.128.0.1", "169.253.1.1",
            "[2606:4700::1111]", "64:ff9b::8.8.8.8", "2002:0808:0808::1"
        ).forEach { assertFalse("should allow $it", AddressGuard.isBlockedName(it)) }
    }

    @Test
    fun `only web addresses can be opened`() {
        listOf("https://a.com", "HTTP://a.com", "data:text/html,hi")
            .forEach { assertTrue(it, AddressGuard.isAllowedJobScheme(it)) }
        listOf("file:///android_asset/secret.json", " FILE:///etc/hosts", "content://x/1", "javascript:1", "a.com", "")
            .forEach { assertFalse(it, AddressGuard.isAllowedJobScheme(it)) }
    }

    @Test
    fun `sockets refuse private addresses before anything is sent`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("secret"))
            server.start()
            val call = { allow: Boolean ->
                OkHttpClient.Builder().socketFactory(AddressGuard.socketFactory { allow }).build()
                    .newCall(Request.Builder().url(server.url("/")).build()).execute().use { it.body!!.string() }
            }

            assertThrows(IOException::class.java) { call(false) }
            assertEquals(0, server.requestCount)
            assertEquals("secret", call(true))
        }
    }
}
