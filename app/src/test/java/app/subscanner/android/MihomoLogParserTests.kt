package app.subscanner.android

import app.subscanner.android.mihomo.MihomoLogDeduper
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

    @Test
    fun dialErrorExtractedFromWarningLine() {
        val line = "time=\"2026-12-31T20:39:00+03:30\" level=warning " +
            "msg=\"[TCP] dial node-0 127.0.0.1:1234 --> www.gstatic.com:443 " +
            "error: node.example.ir:8080 connect error: x509: certificate " +
            "is valid for *.google.com, not graphs.4cdn.de\""
        val err = MihomoLogParser.dialErrorOf(line)!!
        assertTrue(err.startsWith("node.example.ir:8080 connect error: x509:"))
        assertNull(
            MihomoLogParser.dialErrorOf(
                "time=\"t\" level=info msg=\"[TCP] 127.0.0.1:1 --> x:443 using node-0\"",
            ),
        )
    }

    @Test
    fun deduperSuppressesIdenticalRepeatsInWindow() {
        var now = 0L
        val d = MihomoLogDeduper(windowMs = 15_000L, nowMs = { now })
        assertEquals("dial error", d.offer("dial error"))
        now = 1_000L
        assertNull(d.offer("dial error"))
        now = 2_000L
        assertNull(d.offer("dial error"))
        // Different line always passes and resets the repeat tracking.
        assertEquals("other", d.offer("other"))
        now = 3_000L
        assertEquals("dial error", d.offer("dial error"))
        now = 4_000L
        assertNull(d.offer("dial error"))
        now = 20_000L
        assertEquals("dial error (×2 repeated)", d.offer("dial error"))
    }
}
