package com.mellowtel.sdk.connection

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.constants.Endpoints
import com.mellowtel.sdk.engine.DataRequest
import com.mellowtel.sdk.ratelimit.RateLimiter
import com.mellowtel.sdk.util.Logger
import com.mellowtel.sdk.util.SpeedTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * The control channel. Ports websockets.ts.
 *
 * Singleton: exactly one socket per process, regardless of how many times the service restarts.
 */
class WebSocketManager private constructor() {

    companion object {
        @Volatile
        private var instance: WebSocketManager? = null

        @JvmStatic
        fun getInstance(): WebSocketManager = instance ?: synchronized(this) {
            instance ?: WebSocketManager().also { instance = it }
        }

        /**
         * Wait before reconnect attempt [attempt] (1 based): 5s, 10s, 20s ... capped at 5 minutes.
         * Never gives up: a phone that was offline for an hour must come back on its own.
         */
        internal fun reconnectDelayMs(attempt: Int): Long {
            val shift = (attempt - 1).coerceIn(0, 16)
            return (Constants.RECONNECT_DELAY_MS shl shift).coerceAtMost(Constants.MAX_RECONNECT_DELAY_MS)
        }

        /** Up to 20% extra, so phones that lost the same network don't all reconnect at once. */
        private fun withJitter(ms: Long): Long = ms + Random.nextLong(ms / 5 + 1)
    }

    /**
     * OkHttp owns the heartbeat: it emits a protocol level ping frame every
     * [Constants.PING_INTERVAL_MS] and fails the socket if no pong comes back within that window.
     * The Electron client (ws.ping()) and the Go consumer both use protocol pings, not a text
     * "ping" frame, so the server has nothing to reply to if we send text.
     */
    private val client: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(Constants.PING_INTERVAL_MS, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    private var nodeId: String = ""

    @Volatile
    private var state: ConnectionState = ConnectionState.DISCONNECTED

    private var reconnectAttempts = 0

    @Volatile
    private var isVoluntarilyDisconnected = false

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var healthCheckJob: Job? = null

    internal var approval = ApprovalClient()

    /** The approval check that comes before opening the socket. Guarded by [lock]. */
    private var connectJob: Job? = null

    /** Guards [reconnectJob], [reconnectAttempts] and socket creation across socket, network and timer threads. */
    private val lock = Any()
    private var reconnectJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkContext: Context? = null

    /** Set by MellowtelService before [initialize]. */
    var onJobReceived: ((DataRequest) -> Unit)? = null

    /** requests, batchId, parallelExecutions, delayBetweenExecutionsMs */
    var onBatchReceived: ((List<DataRequest>, String, Int, Long) -> Unit)? = null

    var onConnectionStateChanged: ((ConnectionState) -> Unit)? = null

    /** The server sent disconnect_device. Called after the socket is closed, on a socket thread. */
    var onServerDisconnect: (() -> Unit)? = null

    fun initialize(context: Context, identifier: String): Boolean {
        return try {
            if (webSocket != null) return true
            if (state == ConnectionState.CONNECTING) return false
            if (!RateLimiter.shouldContinue(context, increment = false)) {
                Logger.warn("Rate limit reached, not connecting")
                return false
            }
            nodeId = identifier
            val appContext = context.applicationContext
            val connecting = synchronized(lock) {
                isVoluntarilyDisconnected = false
                reconnectAttempts = 0
                reconnectJob?.cancel()
                reconnectJob = null
                establishConnection(appContext)
            }
            startHealthCheck(appContext)
            watchNetwork(appContext)
            connecting
        } catch (e: Exception) {
            Logger.error("initialize failed: ${e.message}", e)
            false
        }
    }

    /** Asks the backend for approval, then opens the socket. Callers hold [lock]. */
    private fun establishConnection(context: Context): Boolean {
        if (webSocket != null || connectJob != null) return true
        setState(ConnectionState.CONNECTING)
        // A test backend (debug builds only) has no approval endpoint.
        if (Endpoints.wsUrl(context) != Constants.WS_URL) return openSocket(context)

        val id = nodeId
        connectJob = scope.launch {
            val self = coroutineContext.job
            val decision = approval.check(context, id)
            synchronized(lock) {
                // disconnect() ran meanwhile, so this answer no longer matters.
                if (connectJob !== self) return@launch
                connectJob = null
                when (decision) {
                    ApprovalClient.Decision.APPROVED -> openSocket(context)
                    ApprovalClient.Decision.FAILED -> scheduleReconnect(context)
                    ApprovalClient.Decision.DENIED -> {
                        setState(ConnectionState.DISCONNECTED)
                        reconnectAttempts = 0
                        val waitMs = approval.remainingMs(context, id) + 1_000
                        Logger.warn("Connection not approved, asking again in ${waitMs / 60_000} min")
                        connectAfter(context, waitMs)
                    }
                }
            }
        }
        return true
    }

    /** The websocket address, with the same details the other SDKs send. `ws_client` is not sent yet. */
    internal fun socketUrl(context: Context, id: String, speedMbps: Int): String =
        "${Endpoints.wsUrl(context)}?device_id=${encode(id)}" +
            "&version=${Constants.VERSION}" +
            "&plugin_id=${encode(context.packageName)}" +
            "&speed_download=$speedMbps" +
            "&platform=${Constants.PLATFORM}" +
            "&manifest_version=${Constants.PLATFORM}"

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** Callers hold [lock]. */
    private fun openSocket(context: Context): Boolean {
        return try {
            val url = socketUrl(context, nodeId, SpeedTest.getLastSpeed(context))
            val request = Request.Builder().url(url).build()
            webSocket = client.newWebSocket(request, createWebSocketListener(context.applicationContext))
            true
        } catch (e: Exception) {
            Logger.error("openSocket failed: ${e.message}", e)
            setState(ConnectionState.DISCONNECTED)
            false
        }
    }

    private fun createWebSocketListener(context: Context): WebSocketListener =
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                synchronized(lock) { reconnectAttempts = 0 }
                setState(ConnectionState.CONNECTED)
                Logger.log("WebSocket connected as $nodeId")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingMessage(context, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Logger.log("WebSocket closed ($code) $reason")
                onSocketGone(context, webSocket)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Logger.error("WebSocket failure: ${t.message}")
                onSocketGone(context, webSocket)
            }
        }

    private fun handleIncomingMessage(context: Context, data: String) {
        try {
            // Some deployments answer with a text pong; nothing to do with it.
            if (data == "pong" || data == "ping") return

            val element = JsonParser.parseString(data)
            if (!element.isJsonObject) return
            val json: JsonObject = element.asJsonObject

            val typeEvent = json.get("type_event")?.takeIf { !it.isJsonNull }?.asString
            when (typeEvent) {
                "batch" -> {
                    handleBatch(context, json)
                    return
                }
                // Server side kill switch: stop taking work until the app restarts the service.
                "disconnect_device" -> {
                    Logger.warn("Server asked this device to disconnect")
                    disconnect(voluntary = true)
                    try { onServerDisconnect?.invoke() } catch (_: Exception) {}
                    return
                }
                // Keep-alive frame, nothing to do.
                "heartbeat" -> return
            }

            // Heartbeats and control frames carry no url.
            val url = json.get("url")?.takeIf { !it.isJsonNull }?.asString
            if (url.isNullOrEmpty()) return

            if (!RateLimiter.shouldContinue(context)) {
                Logger.warn("Rate limit hit, disconnecting")
                disconnect(voluntary = true)
                return
            }

            val request = DataRequest.fromJsonObject(json)
            onJobReceived?.invoke(request)
        } catch (e: Exception) {
            // A malformed message must never take the node offline.
            Logger.error("Failed to handle message: ${e.message}", e)
        }
    }

    private fun handleBatch(context: Context, json: JsonObject) {
        try {
            val rawArray = json.get("batch_array") ?: return
            val arrayJson = if (rawArray.isJsonArray) rawArray.asJsonArray
            else JsonParser.parseString(rawArray.asString).asJsonArray

            val batchId = json.get("batch_id")?.takeIf { !it.isJsonNull }?.asString ?: ""
            val parallel = json.get("parallel_executions_batch")
                ?.takeIf { !it.isJsonNull }?.asInt?.coerceAtLeast(1) ?: 1
            val delay = json.get("delay_between_executions")
                ?.takeIf { !it.isJsonNull }?.asLong ?: 0L

            val requests = mutableListOf<DataRequest>()
            for (item in arrayJson) {
                if (!item.isJsonObject) continue
                if (!RateLimiter.shouldContinue(context)) {
                    Logger.warn("Rate limit hit mid batch, dropping remaining jobs")
                    break
                }
                requests.add(DataRequest.fromJsonObject(item.asJsonObject))
            }

            if (requests.isEmpty()) return
            onBatchReceived?.invoke(requests, batchId, parallel, delay)
        } catch (e: Exception) {
            Logger.error("Failed to handle batch: ${e.message}", e)
        }
    }

    /** A socket closed or failed. Ignores sockets that were already replaced by a newer one. */
    private fun onSocketGone(context: Context, socket: WebSocket) {
        synchronized(lock) {
            val current = webSocket
            if (current != null && current !== socket) return
            resetSocket()
        }
        scheduleReconnect(context)
    }

    /**
     * Backstop for anything the socket callbacks and the network watcher miss. Runs for as long as
     * the node is meant to be online, including while it is offline, which is exactly when it matters.
     */
    private fun startHealthCheck(context: Context) {
        healthCheckJob?.cancel()
        healthCheckJob = scope.launch {
            while (isActive) {
                delay(Constants.HEALTH_CHECK_INTERVAL_MS)
                if (webSocket == null && !isVoluntarilyDisconnected) {
                    Logger.log("Health check: socket dead, reconnecting")
                    scheduleReconnect(context)
                }
            }
        }
    }

    /** Retries with a growing wait (see [reconnectDelayMs]) until connected or told to stop. */
    private fun scheduleReconnect(context: Context) {
        synchronized(lock) {
            if (isVoluntarilyDisconnected || webSocket != null || connectJob != null) return
            if (reconnectJob?.isActive == true) return
            reconnectAttempts++
            val waitMs = withJitter(reconnectDelayMs(reconnectAttempts))
            setState(ConnectionState.RECONNECTING)
            Logger.log("Reconnecting in ${waitMs / 1000}s (attempt $reconnectAttempts)")
            connectAfter(context, waitMs)
        }
    }

    /** Callers hold [lock]. */
    private fun connectAfter(context: Context, waitMs: Long) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(waitMs)
            synchronized(lock) {
                // Cancelled or replaced while waiting for the lock.
                if (reconnectJob !== coroutineContext.job) return@launch
                reconnectJob = null
                if (!isVoluntarilyDisconnected) establishConnection(context)
            }
        }
    }

    /** The network came back: skip the remaining wait and connect now. */
    private fun connectNow(context: Context) {
        synchronized(lock) {
            // If an attempt already under way fails on the old network, retry soon.
            reconnectAttempts = 0
            if (isVoluntarilyDisconnected || webSocket != null || connectJob != null) return
            Logger.log("Network available, reconnecting now")
            reconnectJob?.cancel()
            reconnectJob = null
            establishConnection(context)
        }
    }

    private fun watchNetwork(context: Context) {
        if (networkCallback != null) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = connectNow(context)
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
            networkContext = context
        } catch (e: Exception) {
            Logger.warn("Could not watch network changes: ${e.message}")
        }
    }

    private fun stopWatchingNetwork() {
        val callback = networkCallback ?: return
        networkCallback = null
        try {
            networkContext?.getSystemService(ConnectivityManager::class.java)
                ?.unregisterNetworkCallback(callback)
        } catch (_: Exception) {}
    }

    /** voluntary = stay offline until [initialize] is called again (server kill switch, rate limit, stop). */
    @JvmOverloads
    fun disconnect(voluntary: Boolean = false) {
        synchronized(lock) {
            isVoluntarilyDisconnected = voluntary
            connectJob?.cancel()
            connectJob = null
            if (voluntary) {
                reconnectJob?.cancel()
                reconnectJob = null
            }
            resetSocket()
        }
        if (voluntary) {
            healthCheckJob?.cancel()
            stopWatchingNetwork()
        }
    }

    private fun resetSocket() {
        try { webSocket?.close(1000, "closing") } catch (_: Exception) {}
        webSocket = null
        setState(ConnectionState.DISCONNECTED)
    }

    private fun setState(next: ConnectionState) {
        state = next
        try { onConnectionStateChanged?.invoke(next) } catch (_: Exception) {}
    }

    fun getState(): ConnectionState = state

    fun isConnected(): Boolean = state == ConnectionState.CONNECTED

    /**
     * Tears the connection down and drops the job callbacks.
     *
     * The coroutine scope stays alive: this is a process wide singleton and the host service may be
     * restarted by the system, at which point [initialize] must be able to schedule timers again.
     */
    fun destroy() {
        disconnect(voluntary = true)
        onJobReceived = null
        onBatchReceived = null
        onConnectionStateChanged = null
        onServerDisconnect = null
    }
}
