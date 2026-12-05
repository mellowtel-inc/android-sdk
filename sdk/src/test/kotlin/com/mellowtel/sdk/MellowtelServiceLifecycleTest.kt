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

/** Android 15+ time limits and refused starts must end in a clean stop, never a crash or a stray socket. */
@RunWith(RobolectricTestRunner::class)
class MellowtelServiceLifecycleTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConsentManager.setOptIn(context, false)
    }

    @Test
    fun `time limit stops the service`() {
        val service = Robolectric.buildService(MellowtelService::class.java).get()
        service.onTimeout(1, 1)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `short service timeout stops the service`() {
        val service = Robolectric.buildService(MellowtelService::class.java).get()
        service.onTimeout(1)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `start command after a failed create does not connect`() {
        // onCreate bails out (here: no consent yet), then consent arrives before onStartCommand.
        val controller = Robolectric.buildService(MellowtelService::class.java).create()
        ConsentManager.setOptIn(context, true)

        val result = controller.get().onStartCommand(null, 0, 1)

        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        assertFalse(WebSocketManager.getInstance().isConnected())
    }
}
