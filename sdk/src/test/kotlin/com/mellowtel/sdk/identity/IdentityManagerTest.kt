package com.mellowtel.sdk.identity

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.storage.StorageHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IdentityManagerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        StorageHelper(context).remove(Constants.PREF_IDENTIFIER)
    }

    @Test
    fun `identifier has the expected shape`() {
        val id = IdentityManager.getOrGenerateIdentifier(context, "abc123")

        assertTrue("expected mllwtl_ prefix, got $id", id.startsWith("mllwtl_"))
        val parts = id.split("_")
        assertEquals(3, parts.size)
        assertEquals("abc123", parts[1])
        assertEquals(10, parts[2].length)
        assertTrue(parts[2].all { it.isLetterOrDigit() })
    }

    @Test
    fun `identifier is stable across calls with the same key`() {
        val first = IdentityManager.getOrGenerateIdentifier(context, "abc123")
        val second = IdentityManager.getOrGenerateIdentifier(context, "abc123")

        assertEquals(first, second)
    }

    @Test
    fun `changing the config key keeps the random tail`() {
        val first = IdentityManager.getOrGenerateIdentifier(context, "keyA")
        val second = IdentityManager.getOrGenerateIdentifier(context, "keyB")

        assertNotEquals(first, second)
        assertEquals("mllwtl_keyB_${first.split("_")[2]}", second)
        assertEquals(first.split("_")[2], second.split("_")[2])
    }

    @Test
    fun `identifier is persisted to storage`() {
        val id = IdentityManager.getOrGenerateIdentifier(context, "persisted")

        assertEquals(id, StorageHelper(context).getString(Constants.PREF_IDENTIFIER, ""))
        assertEquals(id, IdentityManager.getIdentifier(context))
    }

    @Test
    fun `a foreign identifier is replaced entirely`() {
        StorageHelper(context).putString(Constants.PREF_IDENTIFIER, "someone_elses_id")

        val id = IdentityManager.getOrGenerateIdentifier(context, "keyC")

        assertTrue(id.startsWith("mllwtl_keyC_"))
        assertEquals(10, id.split("_")[2].length)
    }

    @Test
    fun `generated tails differ between nodes`() {
        val first = IdentityManager.getOrGenerateIdentifier(context, "keyA")
        StorageHelper(context).remove(Constants.PREF_IDENTIFIER)
        val second = IdentityManager.getOrGenerateIdentifier(context, "keyA")

        assertNotEquals(first, second)
    }

    // The newer backend hands out integration ids ("intgr-xxxx") instead of legacy
    // configuration keys. They use "-" internally, so splitting the identifier on "_"
    // must still yield [mllwtl, intgr-xxxx, tail].
    @Test
    fun `integration ids survive the identifier round trip`() {
        val id = IdentityManager.getOrGenerateIdentifier(context, "intgr-a1b2c3d4")

        val parts = id.split("_")
        assertEquals(3, parts.size)
        assertEquals("intgr-a1b2c3d4", parts[1])
        assertEquals(10, parts[2].length)
        assertEquals(id, IdentityManager.getOrGenerateIdentifier(context, "intgr-a1b2c3d4"))
    }

    @Test
    fun `switching from a legacy key to an integration id keeps the tail`() {
        val legacy = IdentityManager.getOrGenerateIdentifier(context, "legacykey")
        val migrated = IdentityManager.getOrGenerateIdentifier(context, "intgr-a1b2c3d4")

        assertEquals(legacy.split("_")[2], migrated.split("_")[2])
        assertEquals("mllwtl_intgr-a1b2c3d4_${legacy.split("_")[2]}", migrated)
    }
}
