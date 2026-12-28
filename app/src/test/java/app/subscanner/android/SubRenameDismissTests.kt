package app.subscanner.android

import app.subscanner.android.ui.screens.subRenameSaveDismisses
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.3.1: saving a renamed sub dismisses its sheet automatically
 * (Armin, 2026-12-28); blank/unchanged names keep the sheet open.
 */
class SubRenameDismissTests {

    @Test
    fun changedNameSavesAndDismisses() {
        assertTrue(subRenameSaveDismisses("ساب من", "0xRadikal · ایران"))
        assertTrue(subRenameSaveDismisses("  My Sub  ", "Old name"))
    }

    @Test
    fun blankNameKeepsSheetOpen() {
        assertFalse(subRenameSaveDismisses("", "Old name"))
        assertFalse(subRenameSaveDismisses("   ", "Old name"))
    }

    @Test
    fun unchangedNameKeepsSheetOpen() {
        assertFalse(subRenameSaveDismisses("Old name", "Old name"))
        assertFalse(subRenameSaveDismisses("  Old name  ", "Old name"))
    }
}
