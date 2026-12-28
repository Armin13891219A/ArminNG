package app.subscanner.android

import app.subscanner.android.core.FailoverPolicy
import app.subscanner.android.core.ScanSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.2.3: «تعویض خودکار کانفیگ» toggle — default OFF, off means never switch. */
class FailoverToggleTests {

    @Test
    fun autoFailoverDefaultsOff() {
        assertFalse(ScanSettings().autoFailover)
    }

    @Test
    fun offNeverAutoSwitches() {
        for (fails in 0..10) {
            assertFalse(
                "fails=$fails must not switch while off",
                FailoverPolicy.shouldAutoSwitch(autoFailoverEnabled = false, consecutiveFails = fails),
            )
        }
    }

    @Test
    fun onSwitchesOnlyAtThreshold() {
        assertFalse(FailoverPolicy.shouldAutoSwitch(true, 0))
        assertFalse(FailoverPolicy.shouldAutoSwitch(true, FailoverPolicy.FAIL_THRESHOLD - 1))
        assertTrue(FailoverPolicy.shouldAutoSwitch(true, FailoverPolicy.FAIL_THRESHOLD))
        assertTrue(FailoverPolicy.shouldAutoSwitch(true, FailoverPolicy.FAIL_THRESHOLD + 3))
        assertEquals(2, FailoverPolicy.FAIL_THRESHOLD)
    }
}
