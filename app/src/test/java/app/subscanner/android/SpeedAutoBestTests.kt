package app.subscanner.android

import app.subscanner.android.core.AutoBest
import app.subscanner.android.core.NodeDetails
import app.subscanner.android.core.SpeedStreamSample
import app.subscanner.android.core.SpeedTest
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.XrayConfigBuilder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedAutoBestTests {

    private fun node(
        host: String,
        pingMs: Int,
        rankMs: Int = pingMs,
        protocol: String = "vless",
        countryCode: String = "DE",
    ): VerifiedNode = VerifiedNode(
        rawConfig = "$protocol://test@$host:443#node",
        details = NodeDetails(protocol = protocol, host = host, port = 443),
        pingMs = pingMs,
        exitIp = host,
        country = countryCode,
        countryCode = countryCode,
        rankMs = rankMs,
    )

    @Test
    fun mbpsUsesRealBytesAndElapsedTime() {
        // 12.5 MB in exactly one second is exactly 100 Mbps.
        assertEquals(100.0, SpeedTest.mbps(12_500_000L, 1_000_000_000L), 0.0001)
        assertEquals(0.0, SpeedTest.mbps(0L, 1_000_000_000L), 0.0)
        assertEquals(0.0, SpeedTest.mbps(1_000_000L, 0L), 0.0)
    }

    @Test
    fun aggregateMbpsUsesParallelWallClockWindow() {
        val samples = listOf(
            SpeedStreamSample(bytes = 6_250_000L, firstByteNs = 0L, endNs = 1_000_000_000L),
            SpeedStreamSample(bytes = 6_250_000L, firstByteNs = 500_000_000L, endNs = 1_000_000_000L),
        )
        assertEquals(100.0, SpeedTest.aggregateMbps(samples), 0.0001)
        assertEquals(12_500_000L, SpeedTest.aggregateBytes(samples))
        assertEquals(0.0, SpeedTest.aggregateMbps(emptyList()), 0.0)
    }

    @Test
    fun speedTestStaysWithinOneMegabyteBudget() {
        // Armin (1.2.2): whole test (warm-up + download + upload) ≤ 1 MB.
        assertEquals(1_000_000L, SpeedTest.TOTAL_BUDGET_BYTES)
        assertTrue(SpeedTest.plannedTotalBytes() <= SpeedTest.TOTAL_BUDGET_BYTES)
        assertEquals(
            SpeedTest.WARMUP_BYTES +
                SpeedTest.DOWNLOAD_STREAMS * SpeedTest.DOWNLOAD_STREAM_BYTES +
                SpeedTest.UPLOAD_STREAMS * SpeedTest.UPLOAD_STREAM_BYTES,
            SpeedTest.plannedTotalBytes(),
        )
    }

    @Test
    fun formatMbpsNeverInventsAValue() {
        assertEquals("—", SpeedTest.formatMbps(0.0))
        assertEquals("—", SpeedTest.formatMbps(Double.NaN))
        assertEquals("9.5", SpeedTest.formatMbps(9.54))
        assertEquals("42", SpeedTest.formatMbps(42.4))
    }

    @Test
    fun autoBestRanksByRankMsAndShowsMedianPing() {
        val jitteryFast = node("203.0.113.1", pingMs = 180, rankMs = 70)
        val steady = node("203.0.113.2", pingMs = 90, rankMs = 85)
        val chosen = AutoBest.chooseFastest(listOf(steady, jitteryFast), emptyList())
        assertEquals("203.0.113.1", chosen?.exitIp)
        assertEquals(180, chosen?.pingMs)
    }

    @Test
    fun autoBestNeverPicksUnprobedOrFirefoxPlaceholder() {
        val unprobed = node("203.0.113.3", pingMs = 0, rankMs = 0)
        val firefox = node("203.0.113.4", pingMs = 1, rankMs = 1, protocol = "firefox")
        assertNull(AutoBest.chooseFastest(listOf(unprobed, firefox), emptyList()))
    }

    @Test
    fun autoBestDeduplicatesAndHonoursExclusions() {
        val first = node("203.0.113.5", pingMs = 80, rankMs = 75)
        val duplicate = node("203.0.113.5", pingMs = 60, rankMs = 55)
        val other = node("203.0.113.6", pingMs = 95, rankMs = 90)
        val chosen = AutoBest.chooseFastest(
            scanned = listOf(first, duplicate, other),
            pinned = emptyList(),
            excludeKeys = setOf(first.details.dedupKey()),
        )
        assertEquals("203.0.113.6", chosen?.exitIp)
    }

    @Test
    fun speedInboundIsAuthenticatedAndRoutedToProxyBeforeBypass() {
        val json = XrayConfigBuilder.buildSocksBridgeVpnConfig(
            speedTestPort = 31_337,
            speedTestUser = "speed-user",
            speedTestPass = "speed-pass",
        )
        val root = JSONObject(json)
        val inbounds = root.getJSONArray("inbounds")
        var speedInbound: JSONObject? = null
        for (i in 0 until inbounds.length()) {
            val inbound = inbounds.getJSONObject(i)
            if (inbound.optString("tag") == "speed-in") speedInbound = inbound
        }
        assertTrue(speedInbound != null)
        assertEquals("127.0.0.1", speedInbound!!.getString("listen"))
        assertEquals(31_337, speedInbound.getInt("port"))
        val settings = speedInbound.getJSONObject("settings")
        assertEquals("password", settings.getString("auth"))
        val users = settings.optJSONArray("users") ?: settings.getJSONArray("accounts")
        assertEquals("speed-user", users.getJSONObject(0).getString("user"))
        assertEquals("speed-pass", users.getJSONObject(0).getString("pass"))

        val rules = root.getJSONObject("routing").getJSONArray("rules")
        var speedRuleIndex = -1
        var firstDirectIndex = Int.MAX_VALUE
        for (i in 0 until rules.length()) {
            val rule = rules.getJSONObject(i)
            val tags = rule.optJSONArray("inboundTag")
            val hasSpeed = tags != null && (0 until tags.length()).any {
                tags.optString(it) == "speed-in"
            }
            if (hasSpeed) {
                speedRuleIndex = i
                assertEquals("proxy", rule.getString("outboundTag"))
            }
            if (rule.optString("outboundTag") == "direct" && i < firstDirectIndex) {
                firstDirectIndex = i
            }
        }
        assertTrue(speedRuleIndex >= 0)
        assertTrue(speedRuleIndex < firstDirectIndex)
    }

    @Test
    fun speedInboundAbsentWithoutCredentials() {
        val json = XrayConfigBuilder.buildSocksBridgeVpnConfig()
        assertFalse(json.contains("speed-in"))
    }
}
