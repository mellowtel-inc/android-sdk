package com.mellowtel.sdk.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mellowtel.sdk.constants.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
class RequestCounterTest {

    private lateinit var context: Context

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date())

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RequestCounter.reset(context)
    }

    @Test
    fun `increment raises the total and today's count`() {
        RequestCounter.incrementRequestCount(context)
        RequestCounter.incrementRequestCount(context)
        RequestCounter.incrementRequestCount(context)

        assertEquals(3, RequestCounter.getTotalRequestCount(context))
        assertEquals(3, RequestCounter.getDailyRequestCount(context))
        assertEquals(3, RequestCounter.getRequestCountForDate(context, today()))
    }

    @Test
    fun `counters start at zero`() {
        assertEquals(0, RequestCounter.getTotalRequestCount(context))
        assertEquals(0, RequestCounter.getDailyRequestCount(context))
        assertTrue(RequestCounter.getDailyRequestsHistory(context).isEmpty())
    }

    @Test
    fun `a new date starts its own daily count while the total carries over`() {
        // Seed history as if the node had run yesterday.
        val storage = StorageHelper(context)
        storage.putInt(Constants.PREF_REQUEST_COUNT_TOTAL, 40)
        storage.putStringMap(Constants.PREF_REQUEST_COUNT_DAILY, mapOf("2020-01-01" to 40))

        RequestCounter.incrementRequestCount(context)

        assertEquals(41, RequestCounter.getTotalRequestCount(context))
        assertEquals(1, RequestCounter.getDailyRequestCount(context))
        assertEquals(40, RequestCounter.getRequestCountForDate(context, "2020-01-01"))
    }

    @Test
    fun `unknown dates report zero`() {
        RequestCounter.incrementRequestCount(context)

        assertEquals(0, RequestCounter.getRequestCountForDate(context, "1999-12-31"))
    }

    @Test
    fun `range query is inclusive on both ends`() {
        StorageHelper(context).putStringMap(
            Constants.PREF_REQUEST_COUNT_DAILY,
            mapOf(
                "2024-01-01" to 1,
                "2024-01-05" to 5,
                "2024-01-10" to 10,
                "2024-02-01" to 20
            )
        )

        val range = RequestCounter.getRequestCountsInRange(context, "2024-01-01", "2024-01-10")

        assertEquals(3, range.size)
        assertEquals(1, range["2024-01-01"])
        assertEquals(5, range["2024-01-05"])
        assertEquals(10, range["2024-01-10"])
    }

    @Test
    fun `range query excludes dates outside the window`() {
        StorageHelper(context).putStringMap(
            Constants.PREF_REQUEST_COUNT_DAILY,
            mapOf("2024-01-01" to 1, "2024-03-01" to 3)
        )

        val range = RequestCounter.getRequestCountsInRange(context, "2024-02-01", "2024-02-28")

        assertTrue(range.isEmpty())
    }

    @Test
    fun `history survives a corrupt stored map`() {
        StorageHelper(context).putString(Constants.PREF_REQUEST_COUNT_DAILY, "{not json")

        assertTrue(RequestCounter.getDailyRequestsHistory(context).isEmpty())

        RequestCounter.incrementRequestCount(context)
        assertEquals(1, RequestCounter.getDailyRequestCount(context))
    }
}
