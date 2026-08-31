package com.mellowtel.sdk.ratelimit

import android.content.Context
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.storage.StorageHelper
import com.mellowtel.sdk.util.Logger

/** Rolling 24 hour job quota. Ports rate-limiter.ts. */
object RateLimiter {

    private const val WINDOW_MS = 24L * 60L * 60L * 1000L

    @JvmStatic
    @JvmOverloads
    @Synchronized
    fun shouldContinue(context: Context, increment: Boolean = true): Boolean {
        val now = System.currentTimeMillis()
        val (timestamp, count) = getRateLimitData(context)

        if (timestamp == 0L || now - timestamp >= WINDOW_MS) {
            setRateLimitData(context, now, if (increment) 1 else 0)
            return true
        }

        if (count < Constants.MAX_DAILY_RATE) {
            if (increment) setRateLimitData(context, timestamp, count + 1)
            return true
        }

        Logger.log("[RateLimiter]: RATE LIMIT REACHED")
        return false
    }

    /** @return window start timestamp (epoch millis) to job count within that window. */
    @JvmStatic
    fun getRateLimitData(context: Context): Pair<Long, Int> {
        val storage = StorageHelper(context)
        return Pair(
            storage.getLong(Constants.PREF_RATE_LIMIT_TIMESTAMP, 0L),
            storage.getInt(Constants.PREF_RATE_LIMIT_COUNT, 0)
        )
    }

    @JvmStatic
    fun setRateLimitData(context: Context, timestamp: Long, count: Int) {
        val storage = StorageHelper(context)
        storage.putLong(Constants.PREF_RATE_LIMIT_TIMESTAMP, timestamp)
        storage.putInt(Constants.PREF_RATE_LIMIT_COUNT, count)
    }

    /** Clears the window. Exposed for tests and for a full opt-out reset. */
    @JvmStatic
    fun reset(context: Context) {
        setRateLimitData(context, 0L, 0)
    }
}
