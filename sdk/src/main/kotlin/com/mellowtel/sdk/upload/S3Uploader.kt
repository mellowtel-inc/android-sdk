package com.mellowtel.sdk.upload

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Signed-URL upload path for binaries (screenshots, files). */
class S3Uploader {

    data class SignedUrl(val uploadUrl: String, val fileName: String)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Asks the backend for a pre-signed PUT target. Returns null if the backend refuses. */
    suspend fun getSignedUrl(recordID: String, contentType: String): SignedUrl? =
        withContext(Dispatchers.IO) {
            try {
                val payload = JsonObject().apply {
                    addProperty("record_id", recordID)
                    addProperty("content_type", contentType)
                }
                val request = Request.Builder()
                    .url(Constants.S3_UPLOAD_ENDPOINT)
                    .post(payload.toString().toRequestBody(JSON_MEDIA))
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Logger.error("getSignedUrl failed: ${response.code}")
                        return@withContext null
                    }
                    val body = response.body?.string().orEmpty()
                    val json = JsonParser.parseString(body).asJsonObject
                    SignedUrl(
                        uploadUrl = json.get("uploadUrl")?.asString ?: return@withContext null,
                        fileName = json.get("fileName")?.asString ?: ""
                    )
                }
            } catch (e: Exception) {
                Logger.error("getSignedUrl error: ${e.message}", e)
                null
            }
        }

    suspend fun uploadToS3(signedUrl: String, data: ByteArray, contentType: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(signedUrl)
                    .put(data.toRequestBody(contentType.toMediaType()))
                    .header("Content-Type", contentType)
                    .header("x-amz-acl", "public-read")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Logger.error("S3 upload failed: ${response.code}")
                        return@withContext false
                    }
                    true
                }
            } catch (e: Exception) {
                Logger.error("S3 upload error: ${e.message}", e)
                false
            }
        }

    private companion object {
        val JSON_MEDIA = "application/json".toMediaType()
    }
}
