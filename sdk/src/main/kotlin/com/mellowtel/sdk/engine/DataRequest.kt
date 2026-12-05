package com.mellowtel.sdk.engine

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.util.Logger

/**
 * One unit of work as it arrives on the wire. Ports data-request.ts.
 *
 * The server mixes camelCase and snake_case keys and ships several structured fields as JSON
 * *strings* (actions, method_headers, classNamesToBeRemoved), so parsing is done by hand in
 * [fromJsonObject] rather than by field binding.
 */
data class DataRequest(
    @SerializedName("url") val url: String,
    @SerializedName("recordID") val recordID: String,
    @SerializedName("orgId") val orgId: String = "",
    @SerializedName("saveHtml") val saveHtml: Boolean = false,
    @SerializedName("saveMarkdown") val saveMarkdown: Boolean = true,
    @SerializedName("saveText") val saveText: Boolean = false,
    @SerializedName("htmlVisualizer") val htmlVisualizer: Boolean = false,
    @SerializedName("fullpageScreenshot") val fullpageScreenshot: Boolean = false,
    @SerializedName("waitBeforeScraping") val waitBeforeScraping: Int = 1,
    /** "default", "none", or a JSON array of selectors. Interpreted by ContentExtractor. */
    @SerializedName("removeCSSselectors") val removeCSSselectors: String = "default",
    @SerializedName("actions") val actions: List<Map<String, Any>> = emptyList(),
    @SerializedName("method") val method: String = "GET_NORMAL",
    @SerializedName("method_endpoint") val methodEndpoint: String? = null,
    @SerializedName("method_payload") val methodPayload: String? = null,
    @SerializedName("method_headers") val methodHeaders: Map<String, String>? = null,
    @SerializedName("parser_job") val parserJob: Boolean = false,
    @SerializedName("cerealObject") val cerealObject: String = "{}",
    @SerializedName("save_html_endpoint") val saveHtmlEndpoint: String = Constants.SAVE_ENDPOINT,
    @SerializedName("screen_width") val screenWidth: Int = 1024,
    @SerializedName("screen_height") val screenHeight: Int = 768,
    @SerializedName("classNamesToBeRemoved") val classNamesToBeRemoved: List<String> = emptyList(),
    @SerializedName("BATCH_execution") val batchExecution: Boolean = false,
    @SerializedName("batch_id") val batchId: String? = null,
    /** Echoed back in the upload, as Electron does. Electron's defaults. */
    @SerializedName("fastLane") val fastLane: Boolean = true,
    @SerializedName("htmlTransformer") val htmlTransformer: String = "none",
    /** The job exactly as it arrived; sent back as requestMessageInfo like Electron. */
    @Transient val rawJson: String? = null
) {
    companion object {
        private val gson = Gson()

        @JvmStatic
        fun fromJson(json: String): DataRequest =
            fromJsonObject(JsonParser.parseString(json).asJsonObject)

        @JvmStatic
        fun fromJsonObject(obj: JsonObject): DataRequest = DataRequest(
            url = obj.str("url") ?: "",
            recordID = obj.str("recordID") ?: "",
            orgId = obj.str("orgId") ?: "",
            saveHtml = obj.bool("saveHtml") ?: false,
            saveMarkdown = obj.bool("saveMarkdown") ?: true,
            saveText = obj.bool("saveText") ?: false,
            htmlVisualizer = obj.bool("htmlVisualizer") ?: false,
            fullpageScreenshot = obj.bool("fullpageScreenshot") ?: false,
            waitBeforeScraping = obj.int("waitBeforeScraping") ?: 1,
            removeCSSselectors = obj.str("removeCSSselectors") ?: "default",
            actions = parseActions(obj.get("actions")),
            method = obj.str("method") ?: "GET_NORMAL",
            methodEndpoint = obj.str("method_endpoint")?.takeIf { it.isNotEmpty() },
            methodPayload = obj.str("method_payload")?.takeIf { it != "no_payload" },
            methodHeaders = parseHeaders(obj.get("method_headers")),
            parserJob = obj.bool("parser_job") ?: false,
            cerealObject = obj.str("cerealObject") ?: "{}",
            saveHtmlEndpoint = obj.str("save_html_endpoint")?.takeIf { it.isNotEmpty() }
                ?: Constants.SAVE_ENDPOINT,
            screenWidth = parseSize(obj.get("screen_width"), 1024),
            screenHeight = parseSize(obj.get("screen_height"), 768),
            classNamesToBeRemoved = parseStringList(obj.get("classNamesToBeRemoved")),
            batchExecution = obj.bool("BATCH_execution") ?: false,
            batchId = obj.str("batch_id")?.takeIf { it.isNotEmpty() },
            fastLane = obj.bool("fastLane") ?: true,
            htmlTransformer = obj.str("htmlTransformer") ?: "none",
            rawJson = obj.toString()
        )

        /** Accepts 1024, "1024" or "1024px". */
        @JvmStatic
        fun parseSize(element: JsonElement?, default: Int): Int {
            if (element == null || element.isJsonNull) return default
            return try {
                if (element.isJsonPrimitive && element.asJsonPrimitive.isNumber) {
                    element.asInt
                } else {
                    element.asString.trim().removeSuffix("px").trim().toDouble().toInt()
                }
            } catch (_: Exception) {
                default
            }
        }

        /** `actions` arrives as a JSON-encoded string, but tolerate a real array too. */
        private fun parseActions(element: JsonElement?): List<Map<String, Any>> {
            if (element == null || element.isJsonNull) return emptyList()
            val type = object : TypeToken<List<Map<String, Any>>>() {}.type
            return try {
                val json = if (element.isJsonArray) element.toString() else element.asString
                if (json.isNullOrEmpty()) emptyList()
                else gson.fromJson<List<Map<String, Any>>>(json, type) ?: emptyList()
            } catch (e: Exception) {
                Logger.warn("Could not parse actions: ${e.message}")
                emptyList()
            }
        }

        private fun parseHeaders(element: JsonElement?): Map<String, String>? {
            if (element == null || element.isJsonNull) return null
            val type = object : TypeToken<Map<String, String>>() {}.type
            return try {
                val json = if (element.isJsonObject) element.toString() else element.asString
                if (json.isNullOrEmpty() || json == "no_headers") null
                else gson.fromJson<Map<String, String>>(json, type)
            } catch (e: Exception) {
                Logger.warn("Could not parse method_headers: ${e.message}")
                null
            }
        }

        private fun parseStringList(element: JsonElement?): List<String> {
            if (element == null || element.isJsonNull) return emptyList()
            val type = object : TypeToken<List<String>>() {}.type
            return try {
                val json = if (element.isJsonArray) element.toString() else element.asString
                if (json.isNullOrEmpty()) emptyList()
                else gson.fromJson<List<String>>(json, type) ?: emptyList()
            } catch (e: Exception) {
                Logger.warn("Could not parse string list: ${e.message}")
                emptyList()
            }
        }

        private fun JsonObject.str(key: String): String? =
            get(key)?.takeIf { !it.isJsonNull }?.let {
                try { it.asString } catch (_: Exception) { it.toString() }
            }

        private fun JsonObject.bool(key: String): Boolean? =
            get(key)?.takeIf { !it.isJsonNull }?.let {
                try {
                    if (it.asJsonPrimitive.isBoolean) it.asBoolean else it.asString.toBoolean()
                } catch (_: Exception) { null }
            }

        private fun JsonObject.int(key: String): Int? =
            get(key)?.takeIf { !it.isJsonNull }?.let {
                try { it.asInt } catch (_: Exception) {
                    try { it.asString.trim().toDouble().toInt() } catch (_: Exception) { null }
                }
            }
    }
}
