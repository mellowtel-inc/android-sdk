package com.mellowtel.sdk.engine

import android.content.Context
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.constants.Endpoints
import com.mellowtel.sdk.identity.IdentityManager
import com.mellowtel.sdk.storage.RequestCounter
import com.mellowtel.sdk.storage.StorageHelper
import com.mellowtel.sdk.upload.ResultUploader
import com.mellowtel.sdk.util.HtmlToMarkdown
import com.mellowtel.sdk.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.util.concurrent.TimeUnit

/**
 * Job pipeline. Mirrors the Electron SDK's processDataRequest: pick a fetch strategy, render or
 * fetch, upload, count.
 */
class CrawlEngine(context: Context) {

    private val appContext: Context = context.applicationContext
    private val pool = WebViewPool(appContext)

    /** Only while a debug build points at a local test backend; see [Endpoints.hasOverrides]. */
    private val allowPrivate = { Endpoints.hasOverrides(appContext) }
    private val extractor = ContentExtractor(pool, allowPrivate)
    private val uploader = ResultUploader(allowPrivate = allowPrivate)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** Only one job renders at a time; the pool holds a single WebView. */
    private val renderSlot = Semaphore(1)

    private val httpClient = OkHttpClient.Builder()
        .socketFactory(AddressGuard.socketFactory(allowPrivate))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun processJob(request: DataRequest) {
        scope.launch { runJob(request) }
    }

    private suspend fun runJob(request: DataRequest) {
        if (request.url.isEmpty() || request.recordID.isEmpty()) {
            Logger.warn("Discarding malformed job (missing url or recordID)")
            return
        }
        try {
            val result = when {
                request.parserJob -> directFetch(request)
                request.methodEndpoint != null -> methodFetch(request)
                else -> renderSlot.withPermit { extractor.extract(request) }
            }

            when (result) {
                is CrawlResult.Success -> {
                    // Like Electron, a job only counts once its result reached the server.
                    val uploaded = uploader.saveCrawl(request, result, nodeIdentifier(), saveEndpointOverride())
                    if (uploaded) {
                        RequestCounter.incrementRequestCount(appContext)
                        Logger.log("Job ${request.recordID} completed")
                    } else {
                        Logger.error("Job ${request.recordID} failed: result could not be uploaded")
                    }
                }
                is CrawlResult.Error -> {
                    Logger.error("Job ${request.recordID} failed: ${result.message}")
                    uploader.reportUnreachable(request, nodeIdentifier(), saveEndpointOverride())
                }
            }
        } catch (e: TimeoutCancellationException) {
            Logger.error("Job ${request.recordID} timed out")
        } catch (e: Exception) {
            Logger.error("Job ${request.recordID} error: ${e.message}", e)
        }
    }

    /** parser_job: the backend only wants the raw document, so skip the WebView entirely. */
    private suspend fun directFetch(request: DataRequest): CrawlResult = withContext(Dispatchers.IO) {
        try {
            withTimeout(Constants.JOB_TIMEOUT_MS) {
                val httpRequest = Request.Builder()
                    .url(request.url)
                    .header("User-Agent", Constants.DESKTOP_USER_AGENT)
                    .get()
                    .build()

                httpClient.newCall(httpRequest).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withTimeout CrawlResult.Error("HTTP ${response.code}")
                    }
                    val html = response.body?.string().orEmpty()
                    CrawlResult.Success(
                        html = html,
                        markdown = if (request.saveMarkdown) toMarkdown(html) else "",
                        text = if (request.saveText) extractor.extractText(html) else "",
                        statusCode = response.code,
                        finalUrl = response.request.url.toString()
                    )
                }
            }
        } catch (e: Exception) {
            CrawlResult.Error("Direct fetch failed: ${e.message}")
        }
    }

    /** method_endpoint jobs: replay an arbitrary HTTP call and hand back the response body. */
    private suspend fun methodFetch(request: DataRequest): CrawlResult = withContext(Dispatchers.IO) {
        try {
            withTimeout(Constants.JOB_TIMEOUT_MS) {
                val endpoint = request.methodEndpoint
                    ?: return@withTimeout CrawlResult.Error("Missing method endpoint")

                val verb = request.method.substringBefore('_').uppercase().ifEmpty { "GET" }
                val contentType = request.methodHeaders
                    ?.entries?.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                    ?.value ?: "application/json"

                val builder = Request.Builder().url(endpoint)
                request.methodHeaders?.forEach { (k, v) -> builder.header(k, v) }
                if (request.methodHeaders?.keys?.none { it.equals("User-Agent", true) } != false) {
                    builder.header("User-Agent", Constants.DESKTOP_USER_AGENT)
                }

                val payload = request.methodPayload
                when (verb) {
                    "POST", "PUT", "PATCH" -> {
                        val body = (payload ?: "").toRequestBody(contentType.toMediaTypeOrNull())
                        builder.method(verb, body)
                    }
                    "DELETE" -> builder.delete()
                    "HEAD" -> builder.head()
                    else -> builder.get()
                }

                httpClient.newCall(builder.build()).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withTimeout CrawlResult.Error("HTTP ${response.code}")
                    }
                    CrawlResult.Success(
                        html = body,
                        markdown = if (request.saveMarkdown) toMarkdown(body) else "",
                        text = body,
                        statusCode = response.code,
                        finalUrl = response.request.url.toString()
                    )
                }
            }
        } catch (e: Exception) {
            CrawlResult.Error("Method fetch failed: ${e.message}")
        }
    }

    /**
     * Runs a server-issued batch: [parallelExecutions] jobs at a time, pausing [delayBetween]
     * milliseconds between chunks. One failing job never stops the batch.
     */
    fun processBatch(
        requests: List<DataRequest>,
        batchId: String,
        parallelExecutions: Int,
        delayBetween: Long
    ) {
        val chunkSize = parallelExecutions.coerceAtLeast(1)
        scope.launch {
            val chunks = requests.chunked(chunkSize)
            chunks.forEachIndexed { index, chunk ->
                chunk.map { request ->
                    async {
                        runJob(request.copy(batchExecution = true, batchId = batchId))
                    }
                }.awaitAll()
                if (index < chunks.lastIndex && delayBetween > 0) delay(delayBetween)
            }
            Logger.log("Batch $batchId finished (${requests.size} jobs)")
        }
    }

    /**
     * Markdown conversion is CPU bound and cannot be interrupted mid-loop, so it runs on the
     * Default dispatcher under its own timeout. A single pathological document must never be able
     * to wedge the node the way an unbounded conversion once did.
     */
    private suspend fun toMarkdown(html: String): String {
        return try {
            withContext(Dispatchers.Default) {
                withTimeout(Constants.MARKDOWN_TIMEOUT_MS) { HtmlToMarkdown.convert(html) }
            }
        } catch (e: TimeoutCancellationException) {
            Logger.warn("Markdown conversion timed out; sending HTML only")
            ""
        } catch (e: Exception) {
            Logger.warn("Markdown conversion failed: ${e.message}")
            ""
        }
    }

    private fun saveEndpointOverride(): String = Endpoints.saveEndpoint(appContext)

    private fun nodeIdentifier(): String {
        val stored = IdentityManager.getIdentifier(appContext)
        if (stored.isNotEmpty()) return stored
        val configKey = StorageHelper(appContext).getString(Constants.PREF_CONFIG_KEY, "")
        return IdentityManager.getOrGenerateIdentifier(appContext, configKey)
    }

    fun destroy() {
        try { pool.destroy() } catch (_: Exception) {}
        scope.cancel()
    }
}
