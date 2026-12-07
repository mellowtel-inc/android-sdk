package com.mellowtel.sdk

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.DialogInterface
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.mellowtel.sdk.consent.ConsentManager
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.storage.StorageHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/** The user is asked once, can change their mind, and a "no" always stops the node. */
@RunWith(RobolectricTestRunner::class)
class ConsentFlowTest {

    private lateinit var activity: Activity
    private val app get() = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    private val answers = mutableListOf<Boolean>()

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        Mellowtel.init(activity, "test-key")
        StorageHelper(activity).remove(Constants.PREF_OPT_IN)
        ShadowDialog.reset()
    }

    private fun ask() = Mellowtel.requestConsent(activity, "a benefit") { answers += it }

    private fun settings() = Mellowtel.showConsentSettings(activity) { answers += it }

    private fun tap(id: Int) {
        ShadowDialog.getLatestDialog().findViewById<View>(id).performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun stoppedService() = app.nextStoppedService?.component?.className

    @Test
    fun `asks only once and then reports the saved answer`() {
        assertNull(Mellowtel.getOptInStatus(activity))
        ask()
        tap(R.id.mellowtelConsentAccept)
        ShadowDialog.reset()

        ask()

        assertNull(ShadowDialog.getLatestDialog())
        assertEquals(listOf(true, true), answers)
    }

    @Test
    fun `a declined user is not asked again`() {
        ask()
        tap(R.id.mellowtelConsentDecline)
        ShadowDialog.reset()

        ask()

        assertNull(ShadowDialog.getLatestDialog())
        assertEquals(listOf(false, false), answers)
        assertEquals(false, Mellowtel.getOptInStatus(activity))
    }

    @Test
    fun `declining stops a running node`() {
        Mellowtel.optIn(activity)
        Mellowtel.start(activity)
        ConsentManager.showConsentDialog(activity, "") { answers += it }

        tap(R.id.mellowtelConsentDecline)

        assertEquals(MellowtelService::class.java.name, stoppedService())
        assertFalse(BootReceiver.shouldRestart(activity))
    }

    @Test
    fun `settings turns sharing off and stops the node`() {
        Mellowtel.optIn(activity)
        settings()

        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertFalse(Mellowtel.isOptedIn(activity))
        assertEquals(MellowtelService::class.java.name, stoppedService())
        assertEquals(listOf(false), answers)
    }

    @Test
    fun `closing settings keeps sharing on`() {
        Mellowtel.optIn(activity)
        settings()

        ShadowDialog.getLatestDialog().cancel()
        ShadowLooper.idleMainLooper()

        assertTrue(Mellowtel.isOptedIn(activity))
        assertNull(stoppedService())
    }

    @Test
    fun `settings shows the full consent dialog before turning sharing on`() {
        Mellowtel.optOut(activity)
        settings()
        assertNotNull(ShadowDialog.getLatestDialog().findViewById<View>(R.id.mellowtelConsentAccept))
        assertNull(app.nextStartedService)

        tap(R.id.mellowtelConsentAccept)

        assertTrue(Mellowtel.isOptedIn(activity))
        assertEquals(MellowtelService::class.java.name, app.nextStartedService?.component?.className)
    }

    @Test
    fun `dialog explains what sharing means`() {
        ask()
        val text = ShadowDialog.getLatestDialog()
            .findViewById<TextView>(R.id.mellowtelConsentMessage).text.toString()
        listOf("load public web pages through your device", "IP address", "mobile data", "a benefit")
            .forEach { assertTrue("missing: $it", text.contains(it)) }
    }
}
