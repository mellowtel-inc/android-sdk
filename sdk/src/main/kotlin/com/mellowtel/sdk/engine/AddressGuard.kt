package com.mellowtel.sdk.engine

import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownHostException
import javax.net.SocketFactory

/**
 * Keeps jobs on the public internet. A job must never reach the phone itself or anything on the
 * user's own network (router, cameras, NAS). Same ranges as NavigationGuard in the iOS SDK, plus
 * names that resolve to such an address.
 */
internal object AddressGuard {

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val JOB_SCHEMES = setOf("http", "https", "data")

    /** A job may only open web pages, never file:// (host app assets) or content://. */
    fun isAllowedJobScheme(url: String): Boolean =
        url.trim().substringBefore(':', "").lowercase() in JOB_SCHEMES

    /** Judges the host as written, without a DNS lookup, so it is safe on the main thread. */
    fun isBlockedName(rawHost: String?): Boolean {
        val host = rawHost.orEmpty().lowercase().removeSurrounding("[", "]").removeSuffix(".")
        if (host.isEmpty() || host.endsWith(".localhost") || host.endsWith(".local")) return true
        if (host.contains(':') || IPV4.matches(host)) {
            return try {
                isPrivate(InetAddress.getByName(host.substringBefore('%')))
            } catch (_: Exception) {
                true
            }
        }
        // No dot: "localhost", "router", "nas". Public sites always have one.
        return !host.contains('.')
    }

    /** [isBlockedName], plus a DNS lookup: a public name can point at a private address. */
    fun isBlockedHost(host: String?): Boolean {
        if (isBlockedName(host)) return true
        return try {
            InetAddress.getAllByName(host!!.removeSurrounding("[", "]")).any { isPrivate(it) }
        } catch (_: UnknownHostException) {
            false // nothing to connect to; the load fails on its own
        }
    }

    fun isPrivate(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> isPrivateV4(address.address, 0)
        is Inet6Address -> isPrivateV6(address)
        else -> true
    }

    private fun isPrivateV4(bytes: ByteArray, offset: Int): Boolean {
        val a = bytes[offset].toInt() and 0xff
        val b = bytes[offset + 1].toInt() and 0xff
        return when (a) {
            0, 10, 127 -> true
            100 -> b in 64..127  // carrier-grade NAT
            169 -> b == 254      // link-local, cloud metadata
            172 -> b in 16..31
            192 -> b == 168
            else -> a >= 224     // multicast, reserved, broadcast
        }
    }

    private fun isPrivateV6(address: Inet6Address): Boolean {
        if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return true
        val b = address.address
        fun at(i: Int) = b[i].toInt() and 0xff
        return when {
            at(0) and 0xfe == 0xfc -> true // fc00::/7, unique local
            // Addresses that carry an IPv4 address inside: judge that one.
            at(0) == 0x20 && at(1) == 0x02 -> isPrivateV4(b, 2) // 6to4
            at(0) == 0x00 && at(1) == 0x64 && at(2) == 0xff && at(3) == 0x9b -> isPrivateV4(b, 12) // NAT64
            (0..9).all { at(it) == 0 } -> isPrivateV4(b, 12) // IPv4-mapped and IPv4-compatible
            else -> false
        }
    }

    /**
     * Sockets that refuse to connect to a private address. This sits below DNS and redirects, so it
     * covers every hop of an OkHttp call.
     */
    fun socketFactory(allowPrivate: () -> Boolean): SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                val address = (endpoint as? InetSocketAddress)?.address
                if (address != null && isPrivate(address) && !allowPrivate()) {
                    throw IOException(BLOCKED)
                }
                super.connect(endpoint, timeout)
            }
        }

        // OkHttp only uses the no-argument version above.
        override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()
        override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(host: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()
    }

    const val BLOCKED = "Blocked: private network address"
}
