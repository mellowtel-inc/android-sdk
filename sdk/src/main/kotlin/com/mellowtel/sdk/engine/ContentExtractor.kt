package com.mellowtel.sdk.engine

import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.util.HtmlToMarkdown
import com.mellowtel.sdk.util.Logger
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Result of rendering one job. */
sealed class CrawlResult {
    data class Success(val html: String, val markdown: String, val text: String) : CrawlResult()
    data class Error(val message: String) : CrawlResult()
}

/**
 * One pending "wait for a page load" at a time. Whichever comes first, a navigation or the
 * timeout, continues the action list exactly once. Main thread only.
 */
internal class NavigationWatcher {
    private var pending: (() -> Unit)? = null
    private var timeout: Runnable? = null
    private var handler: Handler? = null

    fun expect(main: Handler, timeoutMs: Long, onDone: () -> Unit) {
        cancel()
        pending = onDone
        handler = main
        val t = Runnable { fire() }
        timeout = t
        main.postDelayed(t, timeoutMs)
    }

    /** A page finished loading, or the URL changed in page. */
    fun navigated() = fire()

    fun cancel() {
        timeout?.let { handler?.removeCallbacks(it) }
        pending = null
        timeout = null
    }

    private fun fire() {
        val done = pending ?: return
        cancel()
        done()
    }
}

/** Loads a URL in a pooled WebView and pulls the rendered DOM back out. */
class ContentExtractor(private val pool: WebViewPool) {

    private val gson = Gson()

    suspend fun extract(request: DataRequest): CrawlResult {
        val webView = try {
            pool.acquire()
        } catch (e: TimeoutCancellationException) {
            return CrawlResult.Error("Timed out waiting for a WebView")
        }

        var timedOut = false
        return try {
            val html = withTimeout(Constants.JOB_TIMEOUT_MS) {
                loadAndExtract(webView, request)
            }
            when (html) {
                is CrawlResult.Error -> html
                is CrawlResult.Success -> {
                    // Conversion is CPU bound: keep it off the main thread, under its own timeout.
                    val raw = html.html
                    withContext(Dispatchers.Default) {
                        CrawlResult.Success(
                            html = raw,
                            markdown = if (request.saveMarkdown) convertSafely(raw) else "",
                            text = if (request.saveText) extractText(raw) else ""
                        )
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            // The page hung. The WebView is no longer trustworthy, so drop it entirely.
            timedOut = true
            pool.recycle()
            CrawlResult.Error("Job timed out after ${Constants.JOB_TIMEOUT_MS} ms")
        } catch (e: Exception) {
            CrawlResult.Error("Extraction failed: ${e.message}")
        } finally {
            if (!timedOut) pool.release(webView)
        }
    }

    /** Never lets one pathological document hold a worker forever. */
    private suspend fun convertSafely(html: String): String {
        return try {
            withTimeout(Constants.MARKDOWN_TIMEOUT_MS) { HtmlToMarkdown.convert(html) }
        } catch (e: TimeoutCancellationException) {
            Logger.warn("Markdown conversion timed out; sending HTML only")
            ""
        } catch (e: Exception) {
            Logger.warn("Markdown conversion failed: ${e.message}")
            ""
        }
    }

    private suspend fun loadAndExtract(webView: WebView, request: DataRequest): CrawlResult =
        suspendCancellableCoroutine { cont ->
            val settled = AtomicBoolean(false)
            val main = Handler(Looper.getMainLooper())

            fun finish(result: CrawlResult) {
                if (settled.compareAndSet(false, true) && cont.isActive) cont.resume(result)
            }

            // Only the first load starts the job. Later loads (a click that navigates, a redirect)
            // must not run the actions again; they only end a pending navigation wait.
            val started = AtomicBoolean(false)
            val navigation = NavigationWatcher()

            main.post {
                try {
                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (!started.compareAndSet(false, true)) {
                                navigation.navigated()
                                return
                            }
                            val waitMs = request.waitBeforeScraping.coerceIn(0, 30) * 1000L
                            main.postDelayed({
                                runActions(view, request.actions, navigation) {
                                    extractContent(view, request) { result -> finish(result) }
                                }
                            }, waitMs)
                        }

                        // In-page navigation (history.pushState in single-page apps), like
                        // Electron's did-navigate-in-page.
                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                            if (started.get()) navigation.navigated()
                        }

                        override fun onReceivedError(
                            view: WebView,
                            req: WebResourceRequest,
                            error: WebResourceError
                        ) {
                            if (req.isForMainFrame) {
                                finish(CrawlResult.Error("Load failed: ${error.description}"))
                            }
                        }
                    }
                    webView.loadUrl(request.url)
                } catch (e: Exception) {
                    finish(CrawlResult.Error("Could not start load: ${e.message}"))
                }
            }

            cont.invokeOnCancellation {
                main.post { try { webView.stopLoading() } catch (_: Exception) {} }
            }
        }

    /** Runs the job's scripted interactions in order, then continues. Must run on the main thread. */
    private fun runActions(
        webView: WebView,
        actions: List<Map<String, Any>>,
        navigation: NavigationWatcher,
        onDone: () -> Unit
    ) {
        if (actions.isEmpty()) {
            onDone()
            return
        }

        fun step(index: Int) {
            if (index >= actions.size) {
                onDone()
                return
            }
            val action = actions[index]
            if (action["type"]?.toString()?.lowercase() == "wait") {
                runWait(webView, action) { step(index + 1) }
                return
            }
            val script = buildActionScript(action)
            if (script == null) {
                step(index + 1)
                return
            }
            val main = Handler(Looper.getMainLooper())
            val next = { step(index + 1) }
            try {
                if (mayNavigate(action)) {
                    // Like Electron: after a click, wait up to 2s for a page load (or an in-page
                    // navigation), then carry on either way.
                    navigation.expect(main, NAVIGATION_WAIT_MS, next)
                    webView.evaluateJavascript(script, null)
                } else {
                    webView.evaluateJavascript(script) {
                        // Give the page a beat to react before the next action.
                        main.postDelayed(next, ACTION_GAP_MS)
                    }
                }
            } catch (e: Exception) {
                Logger.warn("Action ${index} failed: ${e.message}")
                navigation.cancel()
                step(index + 1)
            }
        }
        step(0)
    }

    /**
     * The wait action, matching Electron: with a selector, poll until it appears (up to the
     * action's timeoutMs); otherwise sleep for `milliseconds`. Runs on the main thread and never
     * blocks it. The job's own timeout still bounds the whole run.
     */
    private fun runWait(webView: WebView, action: Map<String, Any>, onDone: () -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val selector = action["selector"]?.toString()?.takeIf { it.isNotBlank() }
        if (selector == null) {
            main.postDelayed(onDone, waitDurationMs(action))
            return
        }

        val deadline = System.currentTimeMillis() + waitTimeoutMs(action)
        val probe = "!!document.querySelector(${jsString(selector)})"
        fun poll() {
            try {
                webView.evaluateJavascript(probe) { found ->
                    when {
                        found == "true" -> onDone()
                        System.currentTimeMillis() >= deadline -> {
                            Logger.warn("wait: selector $selector not found before timeout")
                            onDone()
                        }
                        else -> main.postDelayed({ poll() }, WAIT_POLL_MS)
                    }
                }
            } catch (e: Exception) {
                Logger.warn("wait failed: ${e.message}")
                onDone()
            }
        }
        poll()
    }

    /** Translates one wire action into JavaScript. Unknown types are skipped. */
    private fun buildActionScript(action: Map<String, Any>): String? {
        val type = action["type"]?.toString() ?: return null
        val selector = action["selector"]?.toString()?.let { jsString(it) }
        val value = action["value"]?.toString()?.let { jsString(it) }

        return when (type.lowercase()) {
            "click" -> selector?.let { "document.querySelector($it)?.click();" }
            "scroll" -> "window.scrollTo(0, document.body.scrollHeight);"
            // Electron's fill: replace the value of the element matching `selector`.
            "fill" -> if (selector != null && value != null) {
                setValueScript("document.querySelector($selector)", value, append = false)
            } else null
            // Electron's type: type `text` into the focused element. Android's older form
            // (`selector` + `value`) is still accepted.
            "type" -> {
                val text = action["text"]?.toString()?.let { jsString(it) } ?: value
                when {
                    text == null -> null
                    selector != null ->
                        setValueScript("document.querySelector($selector)", text, append = true)
                    else -> setValueScript("document.activeElement", text, append = true)
                }
            }
            "submit" -> selector?.let { "document.querySelector($it)?.submit();" }
            "evaluate", "script" -> action["script"]?.toString()
            else -> null
        }
    }

    private fun extractContent(
        webView: WebView,
        request: DataRequest,
        callback: (CrawlResult) -> Unit
    ) {
        try {
            val removeScript = buildRemoveSelectorsScript(request)
            webView.evaluateJavascript(removeScript) {
                webView.evaluateJavascript(
                    "(function() { return document.documentElement.outerHTML; })()"
                ) collect@{ raw ->
                    try {
                        val html = unescapeJs(raw)
                        if (html.isEmpty()) {
                            callback(CrawlResult.Error("Empty document"))
                            return@collect
                        }
                        // Hand the raw document back; conversion happens off the main thread.
                        callback(CrawlResult.Success(html = html, markdown = "", text = ""))
                    } catch (e: Exception) {
                        callback(CrawlResult.Error("Post processing failed: ${e.message}"))
                    }
                }
            }
        } catch (e: Exception) {
            callback(CrawlResult.Error("Could not evaluate extraction script: ${e.message}"))
        }
    }

    /** Builds the DOM pruning script from removeCSSselectors plus any class names to strip. */
    internal fun buildRemoveSelectorsScript(request: DataRequest): String {
        val selectors = mutableListOf<String>()

        when (request.removeCSSselectors) {
            "none" -> Unit
            "default" -> selectors += Constants.DEFAULT_REMOVE_SELECTORS
            else -> selectors += parseSelectorList(request.removeCSSselectors)
        }
        selectors += request.classNamesToBeRemoved.map { ".$it" }

        if (selectors.isEmpty()) return "void(0);"

        return selectors.joinToString("\n") { sel ->
            "try { document.querySelectorAll(${jsString(sel)})" +
                ".forEach(function(el){ el.remove(); }); } catch(e) {}"
        }
    }

    private fun parseSelectorList(raw: String): List<String> = try {
        val type = object : TypeToken<List<String>>() {}.type
        gson.fromJson<List<String>>(raw, type) ?: Constants.DEFAULT_REMOVE_SELECTORS
    } catch (e: Exception) {
        Logger.warn("Unparseable removeCSSselectors, falling back to defaults")
        Constants.DEFAULT_REMOVE_SELECTORS
    }

    /** Crude text fallback: strip markup, collapse whitespace. */
    internal fun extractText(html: String): String = html
        .replace(Regex("(?is)<(script|style|noscript)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?s)<[^>]*>"), " ")
        .replace(Regex("&nbsp;"), " ")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    /**
     * evaluateJavascript hands back a JSON encoded value, so a page's HTML arrives as a quoted,
     * escaped string. Decode it back to the real document.
     */
    internal fun unescapeJs(raw: String?): String {
        if (raw.isNullOrEmpty() || raw == "null") return ""
        return try {
            val element = JsonParser.parseString(raw)
            if (element.isJsonPrimitive) element.asString else raw
        } catch (e: Exception) {
            raw
        }
    }

    private fun jsString(value: String): String = gson.toJson(value)

    internal companion object {
        /**
         * Sets a form value so React, Vue and Angular notice it. Assigning `el.value` directly is
         * swallowed by React's value tracker; calling the prototype's native setter is not. Content
         * editable elements get `insertText`, which frameworks treat as real typing.
         *
         * @param target JavaScript expression for the element.
         * @param value already JSON-encoded string literal.
         */
        internal fun setValueScript(target: String, value: String, append: Boolean): String =
            "(function(){var e=$target;if(!e)return false;var v=$value;" +
                "if(e.focus)e.focus();" +
                "if(e.isContentEditable){" +
                (if (append) "" else "e.textContent='';") +
                "document.execCommand('insertText',false,v);return true;}" +
                "if(!('value' in e))return false;" +
                "var next=${if (append) "(e.value||'')+v" else "v"};" +
                "var p=e instanceof HTMLTextAreaElement?HTMLTextAreaElement.prototype:" +
                "e instanceof HTMLSelectElement?HTMLSelectElement.prototype:HTMLInputElement.prototype;" +
                "var d=Object.getOwnPropertyDescriptor(p,'value');" +
                "if(d&&d.set){d.set.call(e,next);}else{e.value=next;}" +
                "e.dispatchEvent(new Event('input',{bubbles:true}));" +
                "e.dispatchEvent(new Event('change',{bubbles:true}));return true;})();"

        const val ACTION_GAP_MS = 250L
        const val NAVIGATION_WAIT_MS = 2_000L

        /** Actions after which Electron waits for a possible page load. */
        internal fun mayNavigate(action: Map<String, Any>): Boolean =
            when (action["type"]?.toString()?.lowercase()) {
                "click", "dblclick", "submit", "press" -> true
                else -> false
            }
        const val WAIT_POLL_MS = 100L
        const val MAX_WAIT_MS = 30_000L
        const val DEFAULT_WAIT_TIMEOUT_MS = 10_000L

        /** `milliseconds` of a plain wait, clamped to 0..MAX_WAIT_MS. Gson hands numbers over as Double. */
        internal fun waitDurationMs(action: Map<String, Any>): Long =
            action.numberOrNull("milliseconds")?.coerceIn(0L, MAX_WAIT_MS) ?: 0L

        /** How long a selector wait may poll: the action's timeoutMs, else the default. */
        internal fun waitTimeoutMs(action: Map<String, Any>): Long =
            action.numberOrNull("timeoutMs")?.takeIf { it > 0 }?.coerceAtMost(MAX_WAIT_MS)
                ?: DEFAULT_WAIT_TIMEOUT_MS

        private fun Map<String, Any>.numberOrNull(key: String): Long? =
            this[key]?.toString()?.toDoubleOrNull()?.toLong()
    }
}
