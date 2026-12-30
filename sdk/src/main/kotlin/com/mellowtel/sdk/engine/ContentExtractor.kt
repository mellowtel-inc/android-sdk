package com.mellowtel.sdk.engine

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Result of rendering one job. */
sealed class CrawlResult {
    data class Success(
        val html: String,
        val markdown: String,
        val text: String,
        val actionResults: List<ActionResult> = emptyList(),
        /** HTTP status of the main document. */
        val statusCode: Int = 200,
        /** Where the page ended up after redirects and navigation; null means the job's url. */
        val finalUrl: String? = null
    ) : CrawlResult()
    data class Error(val message: String) : CrawlResult()
}

/** One action step's outcome, in Electron's ActionResult format. */
data class ActionResult(
    val index: Int,
    val type: String,
    /** "ok", "skipped", "timeout" or "failed", as in Electron. */
    val status: String,
    val durationMs: Long,
    val reason: String? = null,
    val selector: String? = null
)

/** What to do for one action: run a script, or fail without touching the page. */
internal sealed class ActionPlan {
    data class Run(val script: String) : ActionPlan()
    data class Fail(val reason: String) : ActionPlan()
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
class ContentExtractor(
    private val pool: WebViewPool,
    /** Lets jobs reach private addresses. Local testing only. */
    private val allowPrivate: () -> Boolean = { false }
) {

    private val gson = Gson()

    suspend fun extract(request: DataRequest): CrawlResult {
        if (!AddressGuard.isAllowedJobScheme(request.url)) return CrawlResult.Error("Blocked: not a web address")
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
                        html.copy(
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
            val actionResults = mutableListOf<ActionResult>()
            // WebView reports only error statuses for the main document; no error means 200.
            // The last main-document error seen during the job wins.
            var mainStatus = 200

            // A page with a bad certificate is cancelled without onReceivedError, yet onPageFinished
            // still fires, with the WebView empty. Only a page that really opened reaches
            // doUpdateVisitedHistory (onPageStarted comes too early on old WebViews).
            var pageShown = false
            var certificateError = false

            val guarded = !allowPrivate()
            fun isWeb(url: Uri) = url.scheme.equals("http", true) || url.scheme.equals("https", true)

            fun block(view: WebView) {
                Logger.warn("Job ${request.recordID}: ${AddressGuard.BLOCKED}")
                finish(CrawlResult.Error(AddressGuard.BLOCKED))
                main.post { try { view.stopLoading() } catch (_: Exception) {} }
            }

            // WebView does not report the address it connected to, so look up where the current
            // page lives. Runs [onPublic] on the main thread unless the page is private.
            fun ifPublic(view: WebView, onPublic: () -> Unit) {
                val url = Uri.parse(view.url.orEmpty())
                if (!guarded || !isWeb(url)) {
                    onPublic()
                    return
                }
                Thread {
                    val blocked = AddressGuard.isBlockedHost(url.host)
                    main.post { if (blocked) block(view) else if (!settled.get()) onPublic() }
                }.start()
            }

            main.post {
                try {
                    webView.webViewClient = object : WebViewClient() {
                        // Every page, frame, image and script request, but not where a redirect
                        // leads. Called on a background thread, so a DNS lookup is fine here.
                        override fun shouldInterceptRequest(
                            view: WebView,
                            req: WebResourceRequest
                        ): WebResourceResponse? {
                            if (!guarded || !isWeb(req.url) || !AddressGuard.isBlockedHost(req.url.host)) return null
                            if (req.isForMainFrame) block(view)
                            return WebResourceResponse(
                                "text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0))
                            )
                        }

                        // Page redirects. Main thread, so only the name is checked here.
                        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                            if (!guarded || !isWeb(req.url) || !AddressGuard.isBlockedName(req.url.host)) return false
                            if (req.isForMainFrame) block(view)
                            return true
                        }

                        // Catches a redirect to a public name with a private address.
                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = ifPublic(view) {}

                        // Also called for images and scripts, so it can't fail the job by itself.
                        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                            certificateError = true
                            handler.cancel()
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (certificateError && !pageShown) {
                                finish(CrawlResult.Error("Load failed: bad certificate"))
                                return
                            }
                            if (!started.compareAndSet(false, true)) {
                                navigation.navigated()
                                return
                            }
                            val waitMs = request.waitBeforeScraping.coerceIn(0, 30) * 1000L
                            main.postDelayed({
                                ifPublic(view) {
                                    runActions(view, request.actions, navigation, actionResults) {
                                        ifPublic(view) {
                                            extractContent(view, request) { result ->
                                                finish(
                                                    if (result is CrawlResult.Success) result.copy(
                                                        actionResults = actionResults.toList(),
                                                        statusCode = mainStatus,
                                                        finalUrl = view.url
                                                    ) else result
                                                )
                                            }
                                        }
                                    }
                                }
                            }, waitMs)
                        }

                        override fun onReceivedHttpError(
                            view: WebView,
                            req: WebResourceRequest,
                            response: WebResourceResponse
                        ) {
                            if (req.isForMainFrame) mainStatus = response.statusCode
                        }

                        // In-page navigation (history.pushState in single-page apps), like
                        // Electron's did-navigate-in-page.
                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                            pageShown = true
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
                    // A file the WebView can't show (a zip, or a PDF on older WebViews) starts a
                    // download and the page never finishes, so the job would wait for its timeout.
                    // Nothing is saved. Like Electron, a download started later by an action is
                    // only ignored.
                    webView.setDownloadListener { _, _, _, mimeType, _ ->
                        if (started.get()) return@setDownloadListener
                        val type = mimeType?.takeIf { it.isNotBlank() } ?: "unknown type"
                        Logger.warn("Job ${request.recordID}: address is a file download ($type)")
                        finish(CrawlResult.Error("Load failed: file download ($type)"))
                        main.post { try { webView.stopLoading() } catch (_: Exception) {} }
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

    /**
     * Runs the job's scripted interactions in order, recording one [ActionResult] per step in
     * Electron's format, then continues. Like Electron's default (onActionError "continue"), a
     * failed step is recorded and the next one still runs. Main thread only.
     */
    private fun runActions(
        webView: WebView,
        actions: List<Map<String, Any>>,
        navigation: NavigationWatcher,
        results: MutableList<ActionResult>,
        onDone: () -> Unit
    ) {
        val list = actions.take(MAX_ACTIONS)
        if (list.isEmpty()) {
            onDone()
            return
        }
        val main = Handler(Looper.getMainLooper())

        fun step(index: Int) {
            if (index >= list.size) {
                onDone()
                return
            }
            val action = list[index]
            val type = action["type"]?.toString().orEmpty()
            val started = SystemClock.elapsedRealtime()
            var advanced = false
            var status = STATUS_OK
            var reason: String? = null

            // Records this step exactly once and moves on.
            fun advance() {
                if (advanced) return
                advanced = true
                results += ActionResult(
                    index = index,
                    type = type,
                    status = status,
                    durationMs = SystemClock.elapsedRealtime() - started,
                    reason = reason,
                    selector = action["selector"]?.toString()
                )
                if (status != STATUS_OK) Logger.log("[actions] $type $status (${reason ?: "-"})")
                step(index + 1)
            }
            fun fail(s: String, r: String) {
                status = s
                reason = r
                advance()
            }

            if (type.lowercase() == "wait") {
                runWait(webView, action) { s, r ->
                    status = s
                    reason = r
                    advance()
                }
                return
            }

            when (val plan = planAction(action)) {
                is ActionPlan.Fail -> fail(STATUS_FAILED, plan.reason)
                is ActionPlan.Run -> try {
                    if (mayNavigate(action)) {
                        // Like Electron: after a click, wait up to 2s for a page load (or an
                        // in-page navigation), then carry on either way. A step that clearly
                        // failed (element missing) does not wait.
                        navigation.expect(main, NAVIGATION_WAIT_MS) { advance() }
                        webView.evaluateJavascript(plan.script) { raw ->
                            val outcome = scriptOutcome(unescapeJs(raw))
                            if (outcome != null) {
                                navigation.cancel()
                                fail(STATUS_FAILED, outcome)
                            }
                        }
                    } else {
                        webView.evaluateJavascript(plan.script) { raw ->
                            val outcome = scriptOutcome(unescapeJs(raw))
                            if (outcome != null) {
                                status = STATUS_FAILED
                                reason = outcome
                            }
                            // Give the page a beat to react before the next action.
                            main.postDelayed({ advance() }, ACTION_GAP_MS)
                        }
                    }
                } catch (e: Exception) {
                    navigation.cancel()
                    fail(STATUS_FAILED, e.message ?: "error")
                }
            }
        }
        step(0)
    }

    /**
     * The wait action, matching Electron: with a selector, poll until it appears (up to the
     * action's timeoutMs, else "timeout"); otherwise sleep for `milliseconds`. A wait with
     * neither fails, as in Electron. Never blocks the main thread; the job timeout bounds it.
     */
    private fun runWait(
        webView: WebView,
        action: Map<String, Any>,
        onDone: (status: String, reason: String?) -> Unit
    ) {
        val main = Handler(Looper.getMainLooper())
        val selector = action["selector"]?.toString()?.takeIf { it.isNotBlank() }
        if (selector == null) {
            if (action["milliseconds"] == null) {
                onDone(STATUS_FAILED, "missing_wait_condition")
                return
            }
            main.postDelayed({ onDone(STATUS_OK, null) }, waitDurationMs(action))
            return
        }

        val deadline = System.currentTimeMillis() + waitTimeoutMs(action)
        val probe = "!!document.querySelector(${jsString(selector)})"
        fun poll() {
            try {
                webView.evaluateJavascript(probe) { found ->
                    when {
                        found == "true" -> onDone(STATUS_OK, null)
                        System.currentTimeMillis() >= deadline -> onDone(STATUS_TIMEOUT, "wait_condition")
                        else -> main.postDelayed({ poll() }, WAIT_POLL_MS)
                    }
                }
            } catch (e: Exception) {
                onDone(STATUS_FAILED, e.message ?: "error")
            }
        }
        poll()
    }

    /**
     * Translates one wire action into JavaScript that returns 'ok' or a failure reason, or into
     * an immediate failure. Anything Android cannot do fails as "unsupported_on_android" rather
     * than being skipped, so the job's actionsFailed flag tells the server.
     */
    private fun planAction(action: Map<String, Any>): ActionPlan {
        val type = action["type"]?.toString()?.lowercase()
        if (type.isNullOrEmpty()) return ActionPlan.Fail("missing_type")
        val selector = action["selector"]?.toString()?.takeIf { it.isNotBlank() }?.let { jsString(it) }
        val value = action["value"]?.toString()?.let { jsString(it) }
        val needsSelector = ActionPlan.Fail("missing_selector")

        return when (type) {
            "click" -> selector?.let {
                ActionPlan.Run(
                    "(function(){var e=document.querySelector($it);" +
                        "if(!e)return 'not_found';e.click();return 'ok';})()"
                )
            } ?: needsSelector
            "scroll" -> ActionPlan.Run(
                "(function(){window.scrollTo(0,document.body.scrollHeight);return 'ok';})()"
            )
            // Electron's fill: replace the value of the element matching `selector`.
            "fill", "fill_input", "fill_textarea" -> selector?.let {
                ActionPlan.Run(setValueScript("document.querySelector($it)", value ?: "\"\"", append = false))
            } ?: needsSelector
            // Electron's type: type `text` into the focused element. Android's older form
            // (`selector` + `value`) is still accepted.
            "type", "write" -> {
                val text = action["text"]?.toString()?.let { jsString(it) } ?: value
                when {
                    text == null -> ActionPlan.Fail("missing_text")
                    selector != null ->
                        ActionPlan.Run(setValueScript("document.querySelector($selector)", text, append = true))
                    else -> ActionPlan.Run(setValueScript("document.activeElement", text, append = true))
                }
            }
            "submit" -> selector?.let {
                ActionPlan.Run(
                    "(function(){var e=document.querySelector($it);if(!e)return 'not_found';" +
                        "var f=e.tagName==='FORM'?e:e.form;if(!f)return 'not_a_form';" +
                        "f.submit();return 'ok';})()"
                )
            } ?: needsSelector
            // Android extension (Electron has no evaluate step). Runs in the page's global scope.
            "evaluate", "script" -> action["script"]?.toString()?.let { src ->
                ActionPlan.Run(
                    "(function(){try{(0,eval)(${jsString(src)});return 'ok';}" +
                        "catch(err){return 'error: '+((err&&err.message)||err);}})()"
                )
            } ?: ActionPlan.Fail("missing_script")
            else -> ActionPlan.Fail(UNSUPPORTED)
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
            "(function(){var e=$target;if(!e)return 'not_found';var v=$value;" +
                "if(e.focus)e.focus();" +
                "if(e.isContentEditable){" +
                (if (append) "" else "e.textContent='';") +
                "document.execCommand('insertText',false,v);return 'ok';}" +
                "if(!('value' in e))return 'not_fillable';" +
                "var next=${if (append) "(e.value||'')+v" else "v"};" +
                "var p=e instanceof HTMLTextAreaElement?HTMLTextAreaElement.prototype:" +
                "e instanceof HTMLSelectElement?HTMLSelectElement.prototype:HTMLInputElement.prototype;" +
                "var d=Object.getOwnPropertyDescriptor(p,'value');" +
                "if(d&&d.set){d.set.call(e,next);}else{e.value=next;}" +
                "e.dispatchEvent(new Event('input',{bubbles:true}));" +
                "e.dispatchEvent(new Event('change',{bubbles:true}));return 'ok';})()"

        const val ACTION_GAP_MS = 250L
        const val NAVIGATION_WAIT_MS = 2_000L
        /** Electron's MAX_ACTIONS: later steps are ignored. */
        const val MAX_ACTIONS = 50

        const val STATUS_OK = "ok"
        const val STATUS_FAILED = "failed"
        const val STATUS_TIMEOUT = "timeout"
        const val UNSUPPORTED = "unsupported_on_android"

        /**
         * Reads what an action script returned: null when it succeeded, else the failure reason.
         * A script cut short by navigation returns nothing, which counts as success.
         */
        internal fun scriptOutcome(returned: String): String? =
            if (returned.isEmpty() || returned == STATUS_OK) null else returned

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
