package com.mellowtel.sdk.ratelimit

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mellowtel.sdk.constants.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RateLimiterTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RateLimiter.reset(context)
    }

    @Test
    fun `first request opens a fresh window`() {
        assertTrue(RateLimiter.shouldContinue(context))

        val (timestamp, count) = RateLimiter.getRateLimitData(context)
        assertTrue(timestamp > 0)
        assertEquals(1, count)
    }

    @Test
    fun `requests are allowed up to the daily maximum`() {
        val now = System.currentTimeMillis()
        RateLimiter.setRateLimitData(context, now, Constants.MAX_DAILY_RATE - 1)

        assertTrue(RateLimiter.shouldContinue(context))
        assertEquals(Constants.MAX_DAILY_RATE, RateLimiter.getRateLimitData(context).second)
    }

    @Test
    fun `requests are blocked once the maximum is reached`() {
        val now = System.currentTimeMillis()
        RateLimiter.setRateLimitData(context, now, Constants.MAX_DAILY_RATE)

        assertFalse(RateLimiter.shouldContinue(context))
        // A blocked request must not inflate the counter.
        assertEquals(Constants.MAX_DAILY_RATE, RateLimiter.getRateLimitData(context).second)
    }

    @Test
    fun `the window resets after 24 hours`() {
        val yesterday = System.currentTimeMillis() - (24L * 60 * 60 * 1000) - 1000
        RateLimiter.setRateLimitData(context, yesterday, Constants.MAX_DAILY_RATE)

        assertTrue(RateLimiter.shouldContinue(context))

        val (timestamp, count) = RateLimiter.getRateLimitData(context)
        assertEquals(1, count)
        assertTrue("window should have restarted", timestamp > yesterday)
    }

    @Test
    fun `a window younger than 24 hours is not reset`() {
        val recent = System.currentTimeMillis() - (12L * 60 * 60 * 1000)
        RateLimiter.setRateLimitData(context, recent, 5)

        assertTrue(RateLimiter.shouldContinue(context))

        val (timestamp, count) = RateLimiter.getRateLimitData(context)
        assertEquals(recent, timestamp)
        assertEquals(6, count)
    }

    @Test
    fun `increment false leaves the counter untouched`() {
        val now = System.currentTimeMillis()
        RateLimiter.setRateLimitData(context, now, 7)

        assertTrue(RateLimiter.shouldContinue(context, increment = false))
        assertEquals(7, RateLimiter.getRateLimitData(context).second)
    }

    @Test
    fun `increment false still reports the limit as reached`() {
        RateLimiter.setRateLimitData(context, System.currentTimeMillis(), Constants.MAX_DAILY_RATE)

        assertFalse(RateLimiter.shouldContinue(context, increment = false))
    }
}
