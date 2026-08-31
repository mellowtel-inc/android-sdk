package com.mellowtel.sdk.util

import android.util.Log

/** Tagged logger. Host apps can silence it or tee it into their own UI via [onLog]. */
object Logger {
    private const val TAG = "Mellowtel"

    @JvmStatic
    var enabled: Boolean = true

    /** Optional sink so a host app (or the demo) can mirror log output. */
    @JvmStatic
    var onLog: ((String) -> Unit)? = null

    @JvmStatic
    fun log(message: String) {
        if (!enabled) return
        Log.d(TAG, message)
        emit("[LOG] $message")
    }

    @JvmStatic
    fun warn(message: String) {
        if (!enabled) return
        Log.w(TAG, message)
        emit("[WARN] $message")
    }

    @JvmStatic
    fun error(message: String, throwable: Throwable? = null) {
        if (!enabled) return
        if (throwable != null) Log.e(TAG, message, throwable) else Log.e(TAG, message)
        emit("[ERROR] $message")
    }

    private fun emit(line: String) {
        try {
            onLog?.invoke(line)
        } catch (_: Throwable) {
            // A misbehaving sink must never take down the SDK.
        }
    }
}
