package com.mellowtel.sdk.connection

import android.content.Context
import com.google.gson.JsonParser
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.storage.StorageHelper
import com.mellowtel.sdk.util.Logger
import com.mellowtel.sdk.util.SpeedTest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Asks the backend whether this node may connect, like Electron's websocket-approval.ts. The
 * backend says no when it is full or the user's IP address has opted out.
 *
 * An answer is kept for 30 minutes. A failed request is not an answer and is not kept.
 */
internal class ApprovalClient(
    private val endpoint: String = Constants.APPROVAL_ENDPOINT,
    private val now: () -> Long = System::currentTimeMillis
) {
    enum class Decision { APPROVED, DENIED, FAILED }

    private val client = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Blocking; call off the main thread. */
    fun check(context: Context, nodeId: String): Decision {
        val storage = StorageHelper(context)
        if (remainingMs(storage, nodeId) > 0) {
            return decision(storage.getBoolean(Constants.PREF_APPROVAL_RESULT, false))
        }
        return try {
            val request = Request.Builder().url(url(context, nodeId)).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
                val json = JsonParser.parseString(response.body?.string().orEmpty()).asJsonObject
                val approved = json.get("approval")?.toString() == "true"
                storage.putBoolean(Constants.PREF_APPROVAL_RESULT, approved)
                storage.putString(Constants.PREF_APPROVAL_NODE, nodeId)
                storage.putLong(Constants.PREF_APPROVAL_TIMESTAMP, now())
                Logger.log("Approval result: $approved")
                decision(approved)
            }
        } catch (e: Exception) {
            Logger.warn("Approval request failed: ${e.message}")
            Decision.FAILED
        }
    }

    /** How long the saved answer stays valid; 0 when there is none. */
    fun remainingMs(context: Context, nodeId: String): Long = remainingMs(StorageHelper(context), nodeId)

    private fun remainingMs(storage: StorageHelper, nodeId: String): Long {
        if (storage.getString(Constants.PREF_APPROVAL_NODE) != nodeId) return 0
        val age = now() - storage.getLong(Constants.PREF_APPROVAL_TIMESTAMP)
        // A negative age means the clock was moved back: ask again.
        return if (age < 0) 0 else (Constants.APPROVAL_VALID_MS - age).coerceAtLeast(0)
    }

    private fun decision(approved: Boolean) = if (approved) Decision.APPROVED else Decision.DENIED

    internal fun url(context: Context, nodeId: String): HttpUrl = endpoint.toHttpUrl().newBuilder()
        .addQueryParameter("device_id", nodeId)
        .addQueryParameter("plugin_id", context.packageName)
        .addQueryParameter("version", Constants.VERSION)
        .addQueryParameter("speed_download", SpeedTest.getLastSpeed(context).toString())
        .addQueryParameter("platform", Constants.PLATFORM)
        .addQueryParameter("manifest_version", Constants.PLATFORM)
        .addQueryParameter("ws_client", "new_ws")
        .build()
}
