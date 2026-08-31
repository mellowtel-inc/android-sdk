package com.mellowtel.sdk.constants

import android.content.Context
import com.mellowtel.sdk.BuildConfig
import com.mellowtel.sdk.storage.StorageHelper

/**
 * Resolves the backend endpoints, honouring test overrides.
 *
 * Overrides are persisted rather than held in memory: the foreground service can be restarted by
 * the system without the host app running init() again, and a half-overridden node pointed at the
 * real backend during a test would be worse than useless.
 */
object Endpoints {

    private const val PREF_WS_URL_OVERRIDE = "mellowtel_ws_url_override"
    private const val PREF_SAVE_ENDPOINT_OVERRIDE = "mellowtel_save_endpoint_override"

    @JvmStatic
    fun wsUrl(context: Context): String {
        // Overrides persist, so a build flipped from debug to release must ignore any left behind.
        if (!BuildConfig.DEBUG) return Constants.WS_URL
        return StorageHelper(context).getString(PREF_WS_URL_OVERRIDE, "").ifEmpty { Constants.WS_URL }
    }

    @JvmStatic
    fun saveEndpoint(context: Context): String {
        if (!BuildConfig.DEBUG) return ""
        return StorageHelper(context).getString(PREF_SAVE_ENDPOINT_OVERRIDE, "")
    }

    /** Empty or null clears that override. */
    @JvmStatic
    fun setOverrides(context: Context, wsUrl: String?, saveEndpoint: String?) {
        val storage = StorageHelper(context)
        storage.putString(PREF_WS_URL_OVERRIDE, wsUrl.orEmpty())
        storage.putString(PREF_SAVE_ENDPOINT_OVERRIDE, saveEndpoint.orEmpty())
    }

    @JvmStatic
    fun clearOverrides(context: Context) {
        setOverrides(context, null, null)
    }

    @JvmStatic
    fun hasOverrides(context: Context): Boolean =
        wsUrl(context) != Constants.WS_URL || saveEndpoint(context).isNotEmpty()
}
