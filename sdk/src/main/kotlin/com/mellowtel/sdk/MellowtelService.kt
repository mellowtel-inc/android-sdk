package com.mellowtel.sdk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.mellowtel.sdk.connection.WebSocketManager
import com.mellowtel.sdk.consent.ConsentManager
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.engine.CrawlEngine
import com.mellowtel.sdk.engine.DataRequest
import com.mellowtel.sdk.identity.IdentityManager
import com.mellowtel.sdk.storage.StorageHelper
import com.mellowtel.sdk.util.Logger

/**
 * Keeps the node online. Android only lets a process hold a socket open in the background behind a
 * foreground service with a visible notification, so that notification is mandatory.
 */
class MellowtelService : Service() {

    private var crawlEngine: CrawlEngine? = null

    /** False when onCreate bailed out (no consent, or Android refused the foreground start). */
    private var started = false
    private val wsManager = WebSocketManager.getInstance()

    override fun onCreate() {
        super.onCreate()
        try {
            createNotificationChannel()
            // startForegroundService() requires this call even when we are about to stop.
            startForeground(Constants.NOTIFICATION_ID, buildNotification())

            // Android can recreate a sticky service on its own, without start() being called.
            // Never open the socket unless the user has opted in.
            if (!ConsentManager.isOptedIn(this)) {
                Logger.warn("MellowtelService not started: user has not opted in")
                stopSelf()
                return
            }

            val engine = CrawlEngine(this)
            crawlEngine = engine

            wsManager.onJobReceived = { request ->
                Logger.log("Job received: ${request.url}")
                engine.processJob(request)
            }
            wsManager.onBatchReceived = { requests, batchId, parallel, delay ->
                Logger.log("Batch received: ${requests.size} jobs")
                engine.processBatch(requests, batchId, parallel, delay)
            }
            wsManager.onConnectionStateChanged = { state ->
                Logger.log("Connection state: $state")
            }
            // Server kill switch: an idle foreground service with a permanent notification does
            // nothing useful, so shut down. The app's next start() brings the node back.
            wsManager.onServerDisconnect = {
                Handler(Looper.getMainLooper()).post { shutDown("server sent disconnect_device") }
            }

            val nodeId = IdentityManager.getOrGenerateIdentifier(this, getConfigKey())
            wsManager.initialize(this, nodeId)
            started = true
            Logger.log("MellowtelService started")
        } catch (e: Exception) {
            Logger.error("MellowtelService failed to start: ${e.message}", e)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Covers a sticky restart and consent withdrawn while the service was alive.
        if (!ConsentManager.isOptedIn(this)) {
            Logger.warn("MellowtelService stopping: user has not opted in")
            stopSelf()
            return START_NOT_STICKY
        }
        // onCreate failed (for example Android 15+ refused the foreground start). Without this the
        // socket below would open in a service that is already stopping.
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            if (intent?.action == ACTION_TEST_JOB) {
                val json = intent.getStringExtra(EXTRA_JOB_JSON)
                if (!json.isNullOrEmpty()) {
                    val request = DataRequest.fromJson(json)
                    Logger.log("Injecting test job ${request.recordID} -> ${request.url}")
                    crawlEngine?.processJob(request)
                }
                return START_STICKY
            }
        } catch (e: Exception) {
            Logger.error("Test job injection failed: ${e.message}", e)
        }

        // Reconnect if the socket dropped while the service was already up.
        try {
            if (!wsManager.isConnected()) {
                wsManager.initialize(this, IdentityManager.getOrGenerateIdentifier(this, getConfigKey()))
            }
        } catch (e: Exception) {
            Logger.error("onStartCommand failed: ${e.message}", e)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            wsManager.destroy()
            crawlEngine?.destroy()
            crawlEngine = null
            Logger.log("MellowtelService stopped")
        } catch (e: Exception) {
            Logger.error("Shutdown error: ${e.message}", e)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Android 15+ caps dataSync foreground services at 6 hours a day for apps targeting 35+ and
     * calls this when the time is up. The service must stop within seconds or Android crashes the
     * host app. Declared without `override` because the SDK compiles against API 34, where this
     * overload does not exist yet; the runtime still dispatches to it. Add `override` when
     * compileSdk moves to 35+.
     */
    @Suppress("unused")
    fun onTimeout(startId: Int, fgsType: Int) {
        shutDown("Android foreground service time limit reached")
    }

    /** API 34 variant, called for short services. Same handling. */
    override fun onTimeout(startId: Int) {
        shutDown("Android foreground service time limit reached")
    }

    /** Removes the notification and stops the service; onDestroy releases the socket and engine. */
    private fun shutDown(reason: String) {
        Logger.log("MellowtelService shutting down: $reason")
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            Logger.warn("stopForeground failed: ${e.message}")
        }
        stopSelf()
    }

    companion object {
        /** Test-only: feeds a DataRequest straight into the engine, bypassing the socket. */
        const val ACTION_TEST_JOB = "com.mellowtel.sdk.action.TEST_JOB"
        const val EXTRA_JOB_JSON = "com.mellowtel.sdk.extra.JOB_JSON"
    }

    private fun getConfigKey(): String =
        StorageHelper(this).getString(Constants.PREF_CONFIG_KEY, "")

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                Constants.NOTIFICATION_CHANNEL_ID,
                getString(R.string.mellowtel_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW  // silent, but still visible in the tray
            ).apply {
                description = getString(R.string.mellowtel_notification_channel_description)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, Constants.NOTIFICATION_CHANNEL_ID)
            .setContentTitle(getString(R.string.mellowtel_notification_title))
            .setContentText(getString(R.string.mellowtel_notification_text))
            .setSmallIcon(R.drawable.ic_mellowtel_notification)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
}
