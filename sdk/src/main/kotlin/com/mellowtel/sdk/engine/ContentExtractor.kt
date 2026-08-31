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

            main.post {
                try {
                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            val waitMs = request.waitBeforeScraping.coerceIn(0, 30) * 1000L
                            main.postDelayed({
                                runActions(view, request.actions) {
                                    extractContent(view, request) { result -> finish(result) }
                                }
                            }, waitMs)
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
            val script = buildActionScript(actions[index])
            if (script == null) {
                step(index + 1)
                return
            }
            try {
                webView.evaluateJavascript(script) {
                    // Give the page a beat to react before the next action.
                    Handler(Looper.getMainLooper()).postDelayed({ step(index + 1) }, ACTION_GAP_MS)
                }
            } catch (e: Exception) {
                Logger.warn("Action ${index} failed: ${e.message}")
                step(index + 1)
            }
        }
        step(0)
    }

    /** Translates one wire action into JavaScript. Unknown types are skipped. */
    private fun buildActionScript(action: Map<String, Any>): String? {
        val type = action["type"]?.toString() ?: return null
        val selector = action["selector"]?.toString()?.let { jsString(it) }
        val value = action["value"]?.toString()?.let { jsString(it) }

        return when (type.lowercase()) {
            "click" -> selector?.let { "document.querySelector($it)?.click();" }
            "scroll" -> "window.scrollTo(0, document.body.scrollHeight);"
            "wait" -> "void(0);"
            "fill", "type" -> if (selector != null && value != null) {
                "(function(){var e=document.querySelector($selector);" +
                    "if(e){e.value=$value;" +
                    "e.dispatchEvent(new Event('input',{bubbles:true}));" +
                    "e.dispatchEvent(new Event('change',{bubbles:true}));}})();"
            } else null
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

    private companion object {
        const val ACTION_GAP_MS = 250L
    }
}
