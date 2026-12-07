package com.mellowtel.sdk

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.mellowtel.sdk.connection.ConnectionState
import com.mellowtel.sdk.connection.WebSocketManager
import com.mellowtel.sdk.BuildConfig
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.constants.Endpoints
import com.mellowtel.sdk.consent.ConsentManager
import com.mellowtel.sdk.identity.IdentityManager
import com.mellowtel.sdk.storage.RequestCounter
import com.mellowtel.sdk.storage.StorageHelper
import com.mellowtel.sdk.util.Logger

/**
 * Public entry point. Everything a partner app needs lives here.
 *
 * Typical use:
 * ```
 * Mellowtel.init(context, "your_configuration_key")
 * Mellowtel.requestConsent(activity) { accepted -> if (accepted) Mellowtel.start(activity) }
 * ```
 */
object Mellowtel {

    private var configKey: String = ""
    private var isInitialized = false

    /** Must be called before [start], usually from Application.onCreate. */
    @JvmStatic
    fun init(context: Context, configurationKey: String) {
        configKey = configurationKey
        StorageHelper(context).putString(Constants.PREF_CONFIG_KEY, configurationKey)
        IdentityManager.getOrGenerateIdentifier(context, configurationKey)
        isInitialized = true
        Logger.log("Mellowtel initialized with key: $configurationKey")
    }

    /** Starts the foreground service. No-op unless the user has opted in. */
    @JvmStatic
    fun start(context: Context) {
        require(isInitialized) { "Call Mellowtel.init() first" }
        if (!ConsentManager.isOptedIn(context)) {
            Logger.log("User not opted in, not starting")
            return
        }
        StorageHelper(context).putBoolean(Constants.PREF_SERVICE_ENABLED, true)
        try {
            val intent = Intent(context, MellowtelService::class.java)
            ContextCompat.startForegroundService(context, intent)
        } catch (e: Exception) {
            Logger.error("Could not start service: ${e.message}", e)
        }
    }

    /** Stops the service and closes the socket. */
    @JvmStatic
    fun stop(context: Context) {
        StorageHelper(context).putBoolean(Constants.PREF_SERVICE_ENABLED, false)
        try {
            context.stopService(Intent(context, MellowtelService::class.java))
        } catch (e: Exception) {
            Logger.error("Could not stop service: ${e.message}", e)
        }
    }

    /**
     * Asks for consent with the built-in dialog. Call from an Activity.
     *
     * The user is asked once. After that no dialog appears and [callback] gets their saved answer,
     * so this is safe to call on every launch. Use [showConsentSettings] to let them change it.
     */
    @JvmStatic
    @JvmOverloads
    fun requestConsent(
        activity: Activity,
        incentiveText: String = "",
        callback: (Boolean) -> Unit
    ) {
        ConsentManager.requestConsent(
            activity, ConsentManager.ConsentConfig(benefit = incentiveText), callback
        )
    }

    /**
     * Same as above, with full control over the dialog's copy and legal links.
     *
     * ```
     * Mellowtel.requestConsent(
     *     activity,
     *     ConsentManager.ConsentConfig(benefit = "free access to Image Converter Pro"),
     * ) { accepted -> if (accepted) Mellowtel.start(activity) }
     * ```
     */
    @JvmStatic
    fun requestConsent(
        activity: Activity,
        config: ConsentManager.ConsentConfig,
        callback: (Boolean) -> Unit
    ) {
        ConsentManager.requestConsent(activity, config, callback)
    }

    /**
     * Lets the user turn sharing on or off. Link it from the app's settings screen.
     *
     * Turning it on starts the node, turning it off stops it. [callback] gets the resulting state.
     * Requires [init] first.
     */
    @JvmStatic
    @JvmOverloads
    fun showConsentSettings(
        activity: Activity,
        config: ConsentManager.ConsentConfig = ConsentManager.ConsentConfig(),
        callback: (Boolean) -> Unit = {}
    ) {
        require(isInitialized) { "Call Mellowtel.init() first" }
        val wasOptedIn = isOptedIn(activity)
        ConsentManager.showConsentSettings(activity, config) { optedIn ->
            if (optedIn && !wasOptedIn) start(activity)
            callback(optedIn)
        }
    }

    /** Records consent when the host app runs its own consent UI. */
    @JvmStatic
    fun optIn(context: Context) {
        ConsentManager.setOptIn(context, true)
    }

    /** Withdraws consent and shuts everything down. */
    @JvmStatic
    fun optOut(context: Context) {
        ConsentManager.setOptIn(context, false)
    }

    @JvmStatic
    fun isOptedIn(context: Context): Boolean = ConsentManager.isOptedIn(context)

    /** True or false once the user has answered, null if they were never asked. */
    @JvmStatic
    fun getOptInStatus(context: Context): Boolean? = ConsentManager.getOptInStatus(context)

    @JvmStatic
    fun getNodeId(context: Context): String {
        val key = configKey.ifEmpty { StorageHelper(context).getString(Constants.PREF_CONFIG_KEY, "") }
        return IdentityManager.getOrGenerateIdentifier(context, key)
    }

    @JvmStatic
    fun getConnectionState(): ConnectionState = WebSocketManager.getInstance().getState()

    /** Silences SDK logging. */
    @JvmStatic
    fun setLoggingEnabled(enabled: Boolean) {
        Logger.enabled = enabled
    }

    // --- Test hooks ---
    //
    // These exist so the SDK can be pointed at a local harness during development. They are
    // no-ops in release builds: a shipped app must never be able to redirect a node at an
    // arbitrary server.

    /**
     * Points the node at a different backend. Pass null or "" to clear either override.
     * Takes effect on the next [start]; call [stop] first if the service is already running.
     *
     * @param wsUrl for example "ws://10.0.2.2:8090" (the host machine, seen from an emulator)
     * @param saveEndpoint for example "http://10.0.2.2:8091/save"
     */
    @JvmStatic
    fun setTestEndpoints(context: Context, wsUrl: String?, saveEndpoint: String?) {
        if (!BuildConfig.DEBUG) {
            Logger.warn("setTestEndpoints ignored in a release build")
            return
        }
        Endpoints.setOverrides(context, wsUrl, saveEndpoint)
        Logger.warn("Test endpoints set: ws=$wsUrl save=$saveEndpoint")
    }

    @JvmStatic
    fun clearTestEndpoints(context: Context) {
        if (!BuildConfig.DEBUG) return
        Endpoints.clearOverrides(context)
        Logger.log("Test endpoints cleared")
    }

    @JvmStatic
    fun isUsingTestEndpoints(context: Context): Boolean = Endpoints.hasOverrides(context)

    /**
     * Feeds one job straight into the running engine, bypassing the WebSocket entirely. Useful for
     * exercising render, extract and upload without waiting for the network to dispatch work.
     * The service must already be running.
     */
    @JvmStatic
    fun runTestJob(context: Context, jobJson: String) {
        if (!BuildConfig.DEBUG) {
            Logger.warn("runTestJob ignored in a release build")
            return
        }
        try {
            val intent = Intent(context, MellowtelService::class.java).apply {
                action = MellowtelService.ACTION_TEST_JOB
                putExtra(MellowtelService.EXTRA_JOB_JSON, jobJson)
            }
            ContextCompat.startForegroundService(context, intent)
        } catch (e: Exception) {
            Logger.error("Could not inject test job: ${e.message}", e)
        }
    }

    // --- Stats API ---

    @JvmStatic
    fun getTotalRequestCount(context: Context): Int =
        RequestCounter.getTotalRequestCount(context)

    @JvmStatic
    fun getDailyRequestCount(context: Context): Int =
        RequestCounter.getDailyRequestCount(context)

    @JvmStatic
    fun getRequestCountForDate(context: Context, date: String): Int =
        RequestCounter.getRequestCountForDate(context, date)

    @JvmStatic
    fun getDailyRequestsHistory(context: Context): Map<String, Int> =
        RequestCounter.getDailyRequestsHistory(context)

    @JvmStatic
    fun getRequestCountsInRange(context: Context, startDate: String, endDate: String): Map<String, Int> =
        RequestCounter.getRequestCountsInRange(context, startDate, endDate)
}
