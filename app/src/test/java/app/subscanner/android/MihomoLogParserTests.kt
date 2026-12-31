package app.subscanner.android

import app.subscanner.android.mihomo.MihomoLogParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MihomoLogParserTests {

    @Test
    fun extractsFatalMessageNotTimestamp() {
        val line = "time=\"2026-12-31T19:00:00.123+03:30\" level=fatal " +
            "msg=\"Start Mihomo error: parse config error\""
        assertEquals("fatal", MihomoLogParser.levelOf(line))
        assertTrue(MihomoLogParser.isError(line))
        assertEquals(
            "Start Mihomo error: parse config error",
            MihomoLogParser.messageOf(line),
        )
    }

    @Test
    fun unescapesQuotedMessage() {
        val line = "level=error msg=\"bind: address #in use#\"".replace("#", "\\\"")
        assertEquals("bind: address \"in use\"", MihomoLogParser.messageOf(line))
    }

    @Test
    fun errorFromPrefersLastFatalOverLaterInfo() {
        val lines = listOf(
            "time=\"t0\" level=info msg=\"Start initial configuration in progress\"",
            "time=\"t1\" level=fatal msg=\"boom: bad core\"",
            "time=\"t2\" level=info msg=\"shutting down\"",
        )
        assertEquals("boom: bad core", MihomoLogParser.errorFrom(lines))
    }

    @Test
    fun errorFromFallsBackToLastMessage() {
        val lines = listOf(
            "time=\"t0\" level=info msg=\"first\"",
            "time=\"t1\" level=warning msg=\"second\"",
        )
        assertEquals("second", MihomoLogParser.errorFrom(lines))
    }

    @Test
    fun rawTimestampLineYieldsNoError() {
        // The 1.3.7 bug: the raw last line (a timestamp fragment) became
        // the user-visible error. It must yield null instead.
        assertNull(MihomoLogParser.messageOf("2026-12-31T19:00:00.123+03:30"))
        assertNull(MihomoLogParser.errorFrom(listOf("2026-12-31T19:00:00.123+03:30")))
        assertFalse(MihomoLogParser.isError("level=info msg=\"ok\""))
    }
}
