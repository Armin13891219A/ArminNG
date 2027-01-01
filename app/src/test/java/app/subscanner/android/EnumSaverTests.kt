package app.subscanner.android

import app.subscanner.android.ui.components.AppTab
import app.subscanner.android.ui.components.enumSaver
import app.subscanner.android.ui.components.restoreEnumOrDefault
import org.junit.Assert.assertEquals
import org.junit.Test

class EnumSaverTests {

    @Test
    fun `known name restores matching entry`() {
        assertEquals(
            AppTab.TELEGRAM,
            restoreEnumOrDefault(AppTab.entries.toTypedArray(), "TELEGRAM", AppTab.HOME),
        )
        assertEquals(
            AppTab.SETTINGS,
            restoreEnumOrDefault(AppTab.entries.toTypedArray(), "SETTINGS", AppTab.HOME),
        )
    }

    @Test
    fun `unknown name from older version falls back to default`() {
        // LOGS existed in 1.4.2 and was removed in 1.4.3.
        assertEquals(
            AppTab.HOME,
            restoreEnumOrDefault(AppTab.entries.toTypedArray(), "LOGS", AppTab.HOME),
        )
    }

    @Test
    fun `null and garbage names fall back to default`() {
        assertEquals(
            AppTab.HOME,
            restoreEnumOrDefault(AppTab.entries.toTypedArray(), null, AppTab.HOME),
        )
        assertEquals(
            AppTab.CONFIGS,
            restoreEnumOrDefault(AppTab.entries.toTypedArray(), "T2/a", AppTab.CONFIGS),
        )
    }

    @Test
    fun `saver round-trips by name string`() {
        val saver = enumSaver(AppTab.HOME)
        assertEquals(AppTab.TELEGRAM, saver.restore("TELEGRAM"))
        assertEquals(AppTab.HOME, saver.restore("LOGS"))
    }
}
