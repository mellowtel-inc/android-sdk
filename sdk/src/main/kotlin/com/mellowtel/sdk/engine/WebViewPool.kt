package com.mellowtel.sdk.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.util.Logger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * A pool of hidden WebViews used to render jobs.
 *
 * Size is 1 on Android: a WebView costs tens of megabytes and the SDK runs inside somebody else's
 * app, so concurrency is bought with batching on the server side instead.
 *
 * Every WebView touch happens on the main thread; the pool itself is safe to call from any
 * coroutine.
 */
class WebViewPool(context: Context) {

    private val appContext: Context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val mutex = Mutex()

    private var webView: WebView? = null
    private var usageCount = 0
    private var createdAt = 0L

    @Volatile
    private var isInUse = false

    /**
     * Waits for the pooled WebView, recycling it first if it is worn out.
     * @throws kotlinx.coroutines.TimeoutCancellationException if nothing frees up in time.
     */
    suspend fun acquire(): WebView = withTimeout(Constants.WEBVIEW_ACQUIRE_TIMEOUT_MS) {
        var acquired: WebView? = null
        while (acquired == null) {
            acquired = mutex.withLock { tryAcquireLocked() }
            // Someone else holds it; back off briefly and retry until the timeout fires.
            if (acquired == null) delay(POLL_INTERVAL_MS)
        }
        checkNotNull(acquired)
    }

    /** Caller must hold [mutex]. Returns null when the WebView is busy. */
    private suspend fun tryAcquireLocked(): WebView? {
        if (isInUse) return null
        isInUse = true
        try {
            val existing = webView
            val wv = if (existing == null || needsRecycling()) {
                runOnMain { destroyOnMain(existing) }
                usageCount = 0
                createdAt = System.currentTimeMillis()
                createWebView().also { webView = it }
            } else {
                existing
            }
            usageCount++
            return wv
        } catch (e: Throwable) {
            isInUse = false
            throw e
        }
    }

    /** Wipes per-job state and hands the WebView back to the pool. */
    fun release(webView: WebView) {
        runOnMain {
            try {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.clearHistory()
                webView.clearCache(false)
                webView.webViewClient = android.webkit.WebViewClient()
            } catch (e: Exception) {
                Logger.warn("WebView cleanup failed: ${e.message}")
            } finally {
                isInUse = false
            }
        }
    }

    /**
     * Discards the pooled WebView outright. Used by the job watchdog: a WebView that hung on a
     * page cannot be trusted for the next job.
     */
    fun recycle() {
        runOnMain {
            destroyOnMain(webView)
            webView = null
            usageCount = 0
            createdAt = 0L
            isInUse = false
        }
    }

    private fun needsRecycling(): Boolean {
        val age = System.currentTimeMillis() - createdAt
        return usageCount >= Constants.MAX_WEBVIEW_USAGE || age >= Constants.MAX_WEBVIEW_AGE_MS
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun createWebView(): WebView = suspendCancellableCoroutine { cont ->
        handler.post {
            try {
                val wv = WebView(appContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.setSupportMultipleWindows(false)
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.mediaPlaybackRequiresUserGesture = true  // keeps the node silent
                    settings.loadsImagesAutomatically = true
                    settings.userAgentString = Constants.DESKTOP_USER_AGENT
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                }
                if (cont.isActive) cont.resume(wv)
            } catch (e: Throwable) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }

    fun destroy() {
        runOnMain {
            destroyOnMain(webView)
            webView = null
            isInUse = false
        }
    }

    private fun destroyOnMain(target: WebView?) {
        if (target == null) return
        try {
            target.stopLoading()
            target.loadUrl("about:blank")
            target.removeAllViews()
            target.destroy()
        } catch (e: Exception) {
            Logger.warn("WebView destroy failed: ${e.message}")
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post(block)
    }

    private companion object {
        const val POLL_INTERVAL_MS = 100L
    }
}
