package app.subscanner.android

import app.subscanner.android.core.NetworkTuningPolicy
import app.subscanner.android.core.ScanSettings
import app.subscanner.android.core.XrayConfigBuilder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.2.7: Instagram-slowness bundle — QUIC/MTU defaults + migrations, IPv6 bypass, DoH-only DNS. */
class NetworkTuningTests {

    @Test
    fun defaultsAreQuicBlockedAndMtu1400() {
        val s = ScanSettings()
        assertTrue(s.blockQuic)
        assertEquals(1400, s.vpnMtu)
    }

    @Test
    fun blockQuicMigrationForcesOnOnceThenSticks() {
        assertTrue(NetworkTuningPolicy.migrateBlockQuic(alreadyMigrated = false, saved = false))
        assertTrue(NetworkTuningPolicy.migrateBlockQuic(alreadyMigrated = false, saved = true))
        // After migration the user's toggle choice sticks, even OFF.
        assertFalse(NetworkTuningPolicy.migrateBlockQuic(alreadyMigrated = true, saved = false))
        assertTrue(NetworkTuningPolicy.migrateBlockQuic(alreadyMigrated = true, saved = true))
    }

    @Test
    fun mtuMigrationOnlyMovesUntouched1500() {
        assertEquals(1400, NetworkTuningPolicy.migrateMtu(alreadyMigrated = false, savedMtu = 1500))
        // Deliberate choices are kept.
        assertEquals(1280, NetworkTuningPolicy.migrateMtu(alreadyMigrated = false, savedMtu = 1280))
        assertEquals(1450, NetworkTuningPolicy.migrateMtu(alreadyMigrated = false, savedMtu = 1450))
        // After migration even 1500 sticks.
        assertEquals(1500, NetworkTuningPolicy.migrateMtu(alreadyMigrated = true, savedMtu = 1500))
    }

    @Test
    fun dnsIsDohOnlyTaggedAndPinnedToProxy() {
        val json = JSONObject(XrayConfigBuilder.buildSocksBridgeVpnConfig())
        val dns = json.getJSONObject("dns")
        assertEquals("dns-internal", dns.getString("tag"))
        assertEquals("UseIPv4", dns.getString("queryStrategy"))
        val servers = dns.getJSONArray("servers")
        assertTrue(servers.length() >= 1)
        for (i in 0 until servers.length()) {
            assertTrue(
                "DNS server must be DoH, was ${servers.getString(i)}",
                servers.getString(i).startsWith("https://"),
            )
        }
        val rules = json.getJSONObject("routing").getJSONArray("rules")
        var pinned = false
        for (i in 0 until rules.length()) {
            val r = rules.getJSONObject(i)
            val tags = r.optJSONArray("inboundTag") ?: continue
            for (j in 0 until tags.length()) {
                if (tags.getString(j) == "dns-internal") {
                    assertEquals("proxy", r.getString("outboundTag"))
                    pinned = true
                }
            }
        }
        assertTrue("dns-internal must be pinned to proxy", pinned)
    }

    @Test
    fun ipv6LocalRangesBypassDirectAndQuicBlockedByDefault() {
        val json = JSONObject(XrayConfigBuilder.buildSocksBridgeVpnConfig())
        val rules = json.getJSONObject("routing").getJSONArray("rules")
        var v6Direct = false
        var quicBlocked = false
        for (i in 0 until rules.length()) {
            val r = rules.getJSONObject(i)
            val ips = r.optJSONArray("ip")
            if (ips != null && r.optString("outboundTag") == "direct") {
                val set = (0 until ips.length()).map { ips.getString(it) }.toSet()
                if (set.containsAll(listOf("::1/128", "fe80::/10", "fc00::/7"))) v6Direct = true
            }
            if (r.optString("network") == "udp" && r.optString("port") == "443" &&
                r.optString("outboundTag") == "block"
            ) {
                quicBlocked = true
            }
        }
        assertTrue("IPv6 local ranges must bypass direct", v6Direct)
        assertTrue("QUIC must be blocked by default", quicBlocked)
    }
}
