package com.mellowtel.sdk.upload

import com.google.gson.JsonObject
import com.mellowtel.sdk.engine.CrawlResult
import com.mellowtel.sdk.engine.DataRequest
import com.mellowtel.sdk.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Ships a finished crawl back to the Mellowtel backend. Ports put-to-signed.ts. */
class ResultUploader {

    private val client = OkHttpClient.Builder()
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
            val json = JsonObject().apply {
                addProperty("recordID", request.recordID)
                addProperty("url", request.url)
                addProperty("final_url", request.url)
                addProperty("orgId", request.orgId)
                addProperty("node_identifier", nodeIdentifier)
                addProperty("saveHtml", request.saveHtml)
                addProperty("saveMarkdown", request.saveMarkdown)
                addProperty("saveText", request.saveText)
                addProperty("BATCH_execution", request.batchExecution)
                addProperty("batch_id", request.batchId ?: "")
                addProperty("website_unreachable", false)
                if (request.saveHtml) addProperty("content", result.html)
                if (request.saveMarkdown) addProperty("markDown", result.markdown)
                if (request.saveText) addProperty("text", result.text)
            }

            val body = json.toString().toRequestBody(JSON_MEDIA)
            val endpoint = endpointOverride.ifEmpty { request.saveHtmlEndpoint }
            val httpRequest = Request.Builder()
                .url(endpoint)
                .post(body)
                .build()

            client.newCall(httpRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    Logger.error("Upload failed for ${request.recordID}: ${response.code}")
                    return@withContext false
                }
                Logger.log("Uploaded ${request.recordID}")
                true
            }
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
            val httpRequest = Request.Builder()
                .url(endpointOverride.ifEmpty { request.saveHtmlEndpoint })
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(httpRequest).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Logger.error("Unreachable report failed: ${e.message}")
            false
        }
    }

    private companion object {
        val JSON_MEDIA = "application/json".toMediaType()
    }
}
