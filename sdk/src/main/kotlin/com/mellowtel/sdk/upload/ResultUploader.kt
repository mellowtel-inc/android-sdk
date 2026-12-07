package com.mellowtel.sdk.upload

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mellowtel.sdk.engine.AddressGuard
import com.mellowtel.sdk.engine.CrawlResult
import com.mellowtel.sdk.engine.DataRequest
import com.mellowtel.sdk.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Ships a finished crawl back to the Mellowtel backend. Ports put-to-signed.ts.
 *
 * Unlike Electron, a failed upload is retried: phones drop off the network far more often than
 * desktops. Only failures that can succeed later are retried (network errors, HTTP 408, 429, 5xx).
 *
 * @param retryDelaysMs pause before each retry; its size is the number of retries.
 * @param allowPrivate lets uploads go to a private address. The job names its own save endpoint,
 * so this stays off outside local testing.
 */
class ResultUploader(
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
    allowPrivate: () -> Boolean = { false }
) {

    private val client = OkHttpClient.Builder()
        .socketFactory(AddressGuard.socketFactory(allowPrivate))
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /**
     * @param endpointOverride when non-empty, replaces the job's own save_html_endpoint. Used by
     * the local test harness to catch uploads without touching the real backend.
     */
    @JvmOverloads
    suspend fun saveCrawl(
        request: DataRequest,
        result: CrawlResult.Success,
        nodeIdentifier: String,
        endpointOverride: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val json = buildCrawlBody(request, result, nodeIdentifier)

            val endpoint = endpointOverride.ifEmpty { request.saveHtmlEndpoint }
            val ok = postWithRetry(endpoint, json.toString(), "Upload ${request.recordID}")
            if (ok) Logger.log("Uploaded ${request.recordID}")
            ok
        } catch (e: Exception) {
            Logger.error("Upload error for ${request.recordID}: ${e.message}", e)
            false
        }
    }

    /** Tells the backend a page could not be reached, so the job is not retried forever. */
    @JvmOverloads
    suspend fun reportUnreachable(
        request: DataRequest,
        nodeIdentifier: String,
        endpointOverride: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val json = JsonObject().apply {
                addProperty("recordID", request.recordID)
                addProperty("url", request.url)
                addProperty("orgId", request.orgId)
                addProperty("node_identifier", nodeIdentifier)
                addProperty("website_unreachable", true)
                addProperty("BATCH_execution", request.batchExecution)
                addProperty("batch_id", request.batchId ?: "")
            }
            postWithRetry(
                endpointOverride.ifEmpty { request.saveHtmlEndpoint },
                json.toString(),
                "Unreachable report ${request.recordID}"
            )
        } catch (e: Exception) {
            Logger.error("Unreachable report failed: ${e.message}")
            false
        }
    }

    /**
     * POSTs [body], retrying transient failures. Returns true once the server accepts it, false
     * when every attempt failed or the server rejected it outright.
     */
    private suspend fun postWithRetry(endpoint: String, body: String, label: String): Boolean {
        val attempts = retryDelaysMs.size + 1
        for (attempt in 1..attempts) {
            val retryable = try {
                val httpRequest = Request.Builder()
                    .url(endpoint)
                    .post(body.toRequestBody(JSON_MEDIA))
                    .build()
                client.newCall(httpRequest).execute().use { response ->
                    if (response.isSuccessful) return true
                    Logger.warn("$label: HTTP ${response.code} (attempt $attempt/$attempts)")
                    isRetryable(response.code)
                }
            } catch (e: IOException) {
                Logger.warn("$label: ${e.message} (attempt $attempt/$attempts)")
                true
            }
            if (!retryable) {
                Logger.error("$label failed: server rejected it, not retrying")
                return false
            }
            if (attempt < attempts) delay(retryDelaysMs[attempt - 1])
        }
        Logger.error("$label failed after $attempts attempts")
        return false
    }

    internal companion object {
        val JSON_MEDIA = "application/json".toMediaType()

        /**
         * The upload body, with the same fields and order as Electron's saveCrawl. Android has no
         * cereal or file downloads, so those fields carry Electron's empty values.
         */
        internal fun buildCrawlBody(
            request: DataRequest,
            result: CrawlResult.Success,
            nodeIdentifier: String
        ): JsonObject = JsonObject().apply {
            addProperty("recordID", request.recordID)
            addProperty("fastLane", request.fastLane)
            addProperty("url", request.url)
            addProperty("htmlTransformer", request.htmlTransformer)
            addProperty("orgId", request.orgId)
            addProperty("saveText", request.saveText)
            addProperty("node_identifier", nodeIdentifier)
            addProperty("BATCH_execution", request.batchExecution)
            addProperty("batch_id", request.batchId ?: "")
            addProperty("final_url", result.finalUrl?.takeIf { it.isNotEmpty() } ?: request.url)
            addProperty("website_unreachable", false)
            addProperty("statusCode", result.statusCode)
            add("requestMessageInfo", rawJob(request))
            addProperty("saveHtml", request.saveHtml)
            addProperty("saveMarkdown", request.saveMarkdown)
            addProperty("cereal_result", """{"data":{},"success":true}""")
            addProperty("file_name_bytes", "")
            add("actionResults", JsonArray().apply {
                result.actionResults.forEach { r ->
                    add(JsonObject().apply {
                        addProperty("index", r.index)
                        addProperty("type", r.type)
                        addProperty("status", r.status)
                        addProperty("durationMs", r.durationMs)
                        r.reason?.let { addProperty("reason", it) }
                        r.selector?.let { addProperty("selector", it) }
                    })
                }
            })
            addProperty("actionsFailed", result.actionResults.any { it.status == "failed" || it.status == "timeout" })
            if (request.saveHtml) addProperty("content", result.html)
            if (request.saveMarkdown) addProperty("markDown", result.markdown)
            if (request.saveText) addProperty("text", result.text)
        }

        private fun rawJob(request: DataRequest): JsonObject = try {
            request.rawJson?.let { JsonParser.parseString(it).asJsonObject } ?: JsonObject()
        } catch (e: Exception) {
            JsonObject()
        }
        val DEFAULT_RETRY_DELAYS_MS = listOf(2_000L, 5_000L)

        internal fun isRetryable(code: Int): Boolean = code == 408 || code == 429 || code >= 500
    }
}
