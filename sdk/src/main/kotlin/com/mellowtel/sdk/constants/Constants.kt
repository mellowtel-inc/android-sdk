package com.mellowtel.sdk.constants

/** Protocol level constants. These mirror the TypeScript SDKs so the wire format stays identical. */
object Constants {
    /** Sent as `version` to the approval API and the websocket. The release version is in build.gradle.kts. */
    const val VERSION = "900.0.1"
    const val WS_URL = "wss://ws.mellow.tel"
    const val SAVE_ENDPOINT = "https://request.mellow.tel/"
    const val S3_UPLOAD_ENDPOINT = "https://request.mellow.tel/generate-upload-url"
    const val APPROVAL_ENDPOINT = "https://api.mellow.tel/approval"
    const val TERMS_URL = "https://www.mellow.tel/user-control"
    const val PRIVACY_URL = "https://www.mellow.tel/privacy-policy"

    const val MAX_DAILY_RATE = 15000
    const val PING_INTERVAL_MS = 60_000L           // 60 seconds
    const val PONG_TIMEOUT_MS = 5_000L             // 5 seconds
    const val HEALTH_CHECK_INTERVAL_MS = 900_000L  // 15 minutes
    const val RECONNECT_DELAY_MS = 5_000L          // first retry; doubles on each failure
    const val MAX_RECONNECT_DELAY_MS = 300_000L    // retries never wait longer than 5 minutes
    const val APPROVAL_VALID_MS = 1_800_000L       // an approval answer is kept for 30 minutes
    const val JOB_TIMEOUT_MS = 60_000L             // 60 seconds per job
    const val MARKDOWN_TIMEOUT_MS = 15_000L        // cap on HTML -> Markdown conversion
    const val WEBVIEW_ACQUIRE_TIMEOUT_MS = 50_000L
    const val MAX_WEBVIEW_USAGE = 50
    const val MAX_WEBVIEW_AGE_MS = 300_000L        // 5 minutes

    const val NOTIFICATION_CHANNEL_ID = "mellowtel_service"
    const val NOTIFICATION_ID = 7742

    const val PREF_FILE = "mellowtel_prefs"
    const val PREF_IDENTIFIER = "mllwtl_identifier"
    const val PREF_OPT_IN = "mellowtel_opt_in_status"
    const val PREF_RATE_LIMIT_TIMESTAMP = "mellowtel_rate_limit_timestamp"
    const val PREF_RATE_LIMIT_COUNT = "mellowtel_rate_limit_count"
    const val PREF_REQUEST_COUNT_TOTAL = "mellowtel_request_count_total"
    const val PREF_REQUEST_COUNT_DAILY = "mellowtel_request_count_daily"
    const val PREF_APPROVAL_RESULT = "mellowtel_approval_result"
    const val PREF_APPROVAL_NODE = "mellowtel_approval_node"
    const val PREF_APPROVAL_TIMESTAMP = "mellowtel_approval_timestamp"
    const val PREF_CONFIG_KEY = "mellowtel_config_key"
    /** True between the app's start() and stop(); the boot receiver only restarts a node the app left running. */
    const val PREF_SERVICE_ENABLED = "mellowtel_service_enabled"

    const val PLATFORM = "android"

    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    /** Default CSS selectors stripped from crawled content. */
    val DEFAULT_REMOVE_SELECTORS = listOf(
        "nav", "footer", "script", "style", "svg",
        "noscript", "iframe", "[role='navigation']",
        "[role='banner']", "[role='contentinfo']"
    )
}
