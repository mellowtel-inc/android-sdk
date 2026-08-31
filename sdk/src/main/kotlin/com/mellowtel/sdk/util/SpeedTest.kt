package com.mellowtel.sdk.util

import android.content.Context

/**
 * Reported download speed in Mbps, sent as a query parameter when the node connects.
 * v1 ships a fixed value; a real measurement lands in a later version.
 */
object SpeedTest {
    @JvmStatic
    @Suppress("UNUSED_PARAMETER") // context is part of the shape a real measurement will need
    fun getLastSpeed(context: Context): Int {
        // TODO: implement a real speed test (timed download against a known endpoint).
        return 100
    }
}
