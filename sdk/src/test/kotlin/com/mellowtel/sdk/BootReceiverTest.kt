package com.mellowtel.sdk

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mellowtel.sdk.consent.ConsentManager
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.storage.StorageHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** After a reboot the node comes back only if the user opted in and the app left it running. */
@RunWith(RobolectricTestRunner::class)
class BootReceiverTest {

    private lateinit var context: Context
    private val app get() = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        StorageHelper(context).putString(Constants.PREF_CONFIG_KEY, "test-key")
        StorageHelper(context).putBoolean(Constants.PREF_SERVICE_ENABLED, true)
        ConsentManager.setOptIn(context, true)
    }

    private fun boot(action: String = Intent.ACTION_BOOT_COMPLETED) =
        BootReceiver().onReceive(context, Intent(action))

    @Test
    fun `restarts the service after boot`() {
        boot()
        assertEquals(MellowtelService::class.java.name, app.nextStartedService?.component?.className)
    }

    @Test
    fun `restarts the service after an app update`() {
        boot(Intent.ACTION_MY_PACKAGE_REPLACED)
        assertEquals(MellowtelService::class.java.name, app.nextStartedService?.component?.className)
    }

    @Test
    fun `stays off without consent`() {
        ConsentManager.setOptIn(context, false)
        boot()
        assertNull(app.nextStartedService)
    }

    @Test
    fun `stays off when the app stopped the node`() {
        StorageHelper(context).putBoolean(Constants.PREF_SERVICE_ENABLED, false)
        boot()
        assertNull(app.nextStartedService)
    }

    @Test
    fun `stays off before the app was ever initialized`() {
        StorageHelper(context).putString(Constants.PREF_CONFIG_KEY, "")
        boot()
        assertNull(app.nextStartedService)
    }

    @Test
    fun `ignores other broadcasts`() {
        boot(Intent.ACTION_SCREEN_ON)
        assertNull(app.nextStartedService)
    }
}
