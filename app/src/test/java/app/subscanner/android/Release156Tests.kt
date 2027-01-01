package app.subscanner.android

import app.subscanner.android.core.ScanSettings
import app.subscanner.android.core.SubAutoUpdateInterval
import app.subscanner.android.core.NodeDetails
import app.subscanner.android.core.ParsedNode
import app.subscanner.android.scan.AutoScanPolicy
import app.subscanner.android.scan.ScanCandidateOrdering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Release156Tests {
    @Test
    fun `entry always scans existing configs regardless of update interval`() {
        val lastUpdate = 10_000_000_000L
        for (interval in SubAutoUpdateInterval.entries) {
            val now = lastUpdate + 1_000L
            assertTrue(
                AutoScanPolicy.shouldScanOnEntry(
                    nowMs = now,
                    lastEntryScanStartedAtMs = 0L,
                    isRunning = false,
                ),
            )
            assertEquals(
                interval == SubAutoUpdateInterval.EVERY_ENTRY,
                AutoScanPolicy.shouldUpdateSubscriptions(now, interval, lastUpdate),
            )
        }
        assertEquals(SubAutoUpdateInterval.DAILY, ScanSettings().subAutoUpdateInterval)
    }

    @Test
    fun `due update is paired with entry scan`() {
        val lastUpdate = 10_000_000_000L
        val now = lastUpdate + SubAutoUpdateInterval.DAILY.intervalMs
        assertTrue(
            AutoScanPolicy.shouldUpdateSubscriptions(
                now,
                SubAutoUpdateInterval.DAILY,
                lastUpdate,
            ),
        )
        assertTrue(
            AutoScanPolicy.shouldScanOnEntry(
                nowMs = now,
                lastEntryScanStartedAtMs = 0L,
                isRunning = false,
            ),
        )
    }

    @Test
    fun `running scan and rapid reentry are only entry scan guards`() {
        val started = 1_000_000L
        assertFalse(
            AutoScanPolicy.shouldScanOnEntry(
                nowMs = started + AutoScanPolicy.ENTRY_DEBOUNCE_MS,
                lastEntryScanStartedAtMs = started,
                isRunning = true,
            ),
        )
        assertFalse(
            AutoScanPolicy.shouldScanOnEntry(
                nowMs = started + AutoScanPolicy.ENTRY_DEBOUNCE_MS - 1L,
                lastEntryScanStartedAtMs = started,
                isRunning = false,
            ),
        )
    }

    private fun node(host: String, tcpPingMs: Int) = ParsedNode(
        rawConfig = "vless://id@$host:443#x",
        details = NodeDetails(
            protocol = "vless", host = host, port = 443, uuid = "id",
            net = "tcp", security = "tls", sni = host,
        ),
        tcpPingMs = tcpPingMs,
    )

    @Test
    fun `tcp and dns failures are ordering hints and never drop candidates`() {
        val slowAlive = node("slow.example", 2_900)
        val dnsFailed = node("dns-failed.example", Int.MAX_VALUE)
        val tcpFailed = node("tcp-failed.example", Int.MAX_VALUE)
        val fast = node("fast.example", 40)
        val udpNative = node("udp.example", Int.MAX_VALUE)
        val input = listOf(slowAlive, dnsFailed, tcpFailed, fast, udpNative)
        val ordered = ScanCandidateOrdering.orderByTcpHint(input)
        assertEquals(input.size, ordered.size)
        assertEquals(input.map { it.details.host }.toSet(), ordered.map { it.details.host }.toSet())
        assertTrue(ordered.indexOf(fast) < ordered.indexOf(slowAlive))
    }

    @Test
    fun `all unknown candidates survive ordering`() {
        val input = listOf(
            node("a.example", Int.MAX_VALUE),
            node("b.example", Int.MAX_VALUE),
        )
        assertEquals(input, ScanCandidateOrdering.orderByTcpHint(input))
    }
}
