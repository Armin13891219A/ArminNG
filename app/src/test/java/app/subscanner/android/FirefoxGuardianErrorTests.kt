package app.subscanner.android

import app.subscanner.android.firefox.FirefoxCoreManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.2.5: guardian HTTP 406 (Fastly challenge) — friendly message + transient retry. */
class FirefoxGuardianErrorTests {

    @Test
    fun parsesGuardianHttpCode() {
        assertEquals(406, FirefoxCoreManager.guardianHttpCode("guardian returned HTTP 406"))
        assertEquals(451, FirefoxCoreManager.guardianHttpCode("guardian returned HTTP 451: region"))
        assertEquals(null, FirefoxCoreManager.guardianHttpCode("network unreachable"))
    }

    @Test
    fun transientCodesRetry() {
        assertTrue(FirefoxCoreManager.isTransientGuardianError("guardian returned HTTP 406"))
        assertTrue(FirefoxCoreManager.isTransientGuardianError("guardian returned HTTP 429"))
        assertTrue(FirefoxCoreManager.isTransientGuardianError("guardian returned HTTP 503"))
        assertTrue(FirefoxCoreManager.isTransientGuardianError("request timed out"))
        assertFalse(FirefoxCoreManager.isTransientGuardianError("guardian returned HTTP 403"))
        assertFalse(FirefoxCoreManager.isTransientGuardianError("guardian returned HTTP 451"))
    }

    @Test
    fun friendlyMessageHidesRaw406() {
        val fa = FirefoxCoreManager.friendlyFirefoxError("guardian returned HTTP 406", fa = true)
        val en = FirefoxCoreManager.friendlyFirefoxError("guardian returned HTTP 406", fa = false)
        assertFalse(fa.contains("406"))
        assertFalse(en.contains("406"))
        assertTrue(fa.isNotBlank() && en.isNotBlank())
    }

    @Test
    fun unknownErrorPassesThrough() {
        assertEquals("boom", FirefoxCoreManager.friendlyFirefoxError("boom", fa = true))
        assertEquals("", FirefoxCoreManager.friendlyFirefoxError("  ", fa = false))
    }
}
