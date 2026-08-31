package com.mellowtel.sdk.storage

import android.content.Context
import com.mellowtel.sdk.constants.Constants
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Lifetime and per-day job counters. Ports request-counter.ts. */
object RequestCounter {

    private fun dateFormat(): SimpleDateFormat =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    private fun currentDate(): String = dateFormat().format(Date())

    @JvmStatic
    @Synchronized
    fun incrementRequestCount(context: Context) {
        val storage = StorageHelper(context)
        val today = currentDate()

        val total = storage.getInt(Constants.PREF_REQUEST_COUNT_TOTAL, 0)
        storage.putInt(Constants.PREF_REQUEST_COUNT_TOTAL, total + 1)

        val history = storage.getStringMap(Constants.PREF_REQUEST_COUNT_DAILY).toMutableMap()
        history[today] = (history[today] ?: 0) + 1
        storage.putStringMap(Constants.PREF_REQUEST_COUNT_DAILY, history)
    }

    @JvmStatic
    fun getTotalRequestCount(context: Context): Int =
        StorageHelper(context).getInt(Constants.PREF_REQUEST_COUNT_TOTAL, 0)

    @JvmStatic
    fun getDailyRequestCount(context: Context): Int =
        getRequestCountForDate(context, currentDate())

    /** @param date in YYYY-MM-DD form. */
    @JvmStatic
    fun getRequestCountForDate(context: Context, date: String): Int =
        getDailyRequestsHistory(context)[date] ?: 0

    @JvmStatic
    fun getDailyRequestsHistory(context: Context): Map<String, Int> =
        StorageHelper(context).getStringMap(Constants.PREF_REQUEST_COUNT_DAILY)

    /** Inclusive on both ends. Dates in YYYY-MM-DD form. */
    @JvmStatic
    fun getRequestCountsInRange(
        context: Context,
        startDate: String,
        endDate: String
    ): Map<String, Int> {
        val history = getDailyRequestsHistory(context)
        // The keys are zero padded ISO dates, so lexicographic comparison is chronological.
        return history.filterKeys { it in startDate..endDate }.toSortedMap()
    }

    @JvmStatic
    fun reset(context: Context) {
        val storage = StorageHelper(context)
        storage.putInt(Constants.PREF_REQUEST_COUNT_TOTAL, 0)
        storage.putStringMap(Constants.PREF_REQUEST_COUNT_DAILY, emptyMap())
    }
}
