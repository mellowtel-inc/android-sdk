package com.mellowtel.sdk

import android.app.Service
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mellowtel.sdk.connection.WebSocketManager
import com.mellowtel.sdk.consent.ConsentManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** A sticky restart must never bring the node online for a user who has not opted in. */
@RunWith(RobolectricTestRunner::class)
class MellowtelServiceConsentTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConsentManager.setOptIn(context, false)
    }

    @Test
    fun `service stops itself without consent`() {
        val controller = Robolectric.buildService(MellowtelService::class.java).create()
        val service = controller.get()

        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(WebSocketManager.getInstance().isConnected())
    }

    @Test
    fun `restart without consent is not sticky`() {
        val service = Robolectric.buildService(MellowtelService::class.java).create().get()
        val result = service.onStartCommand(null, 0, 1)

        assertEquals(Service.START_NOT_STICKY, result)
    }
}
