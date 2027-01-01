package app.subscanner.android

import app.subscanner.android.ui.theme.Strings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StringsTests {

    @Test
    fun `both locales instantiate with nested telegram strings`() {
        assertEquals("Telegram", Strings.En.telegram.title)
        assertEquals("تلگرام", Strings.Fa.telegram.title)
        assertEquals("Telegram", Strings.En.navTelegram)
        assertEquals("تلگرام", Strings.Fa.navTelegram)
    }

    @Test
    fun `strings constructor stays under ART invoke register limit`() {
        // ART invoke-range encodes the argument-register count in one byte
        // (max 255, including `this`). 1.4.3 flattened 47 telegram fields
        // into Strings (295 params) and crashed every launch with
        // VerifyError. Keep a safety margin below the limit.
        val paramCount = Strings::class.java.declaredConstructors
            .maxOf { it.parameterCount }
        assertTrue(
            "Strings constructor has $paramCount params; must stay <= 220",
            paramCount <= 220,
        )
    }
}
