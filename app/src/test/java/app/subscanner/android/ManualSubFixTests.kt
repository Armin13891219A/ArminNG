package app.subscanner.android

import app.subscanner.android.core.SubParser
import app.subscanner.android.core.XrayConfigBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the manual (private) subscription bug:
 * configs from a full Xray JSON subscription all showed the name "proxy"
 * and tapping them could crash/close the app.
 */
class ManualSubFixTests {

    // v2rayNG/Hiddify-style JSON subscription: an array of full Xray configs.
    // The real name lives in the root "remarks" field; every proxy outbound
    // is tagged literally "proxy" (direct/block outbounds follow it).
    private val xrayJsonSub = """
        [
          {
            "remarks": "DE-Frankfurt-1",
            "outbounds": [
              {
                "tag": "proxy",
                "protocol": "vless",
                "settings": {
                  "vnext": [{
                    "address": "203.0.113.10",
                    "port": 443,
                    "users": [{ "id": "11111111-1111-1111-1111-111111111111", "encryption": "none", "flow": "xtls-rprx-vision" }]
                  }]
                },
                "streamSettings": {
                  "network": "tcp",
                  "security": "reality",
                  "realitySettings": {
                    "serverName": "example.com",
                    "fingerprint": "chrome",
                    "publicKey": "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_abc",
                    "shortId": "a1b2"
                  }
                }
              },
              { "tag": "direct", "protocol": "freedom", "settings": {} },
              { "tag": "block", "protocol": "blackhole", "settings": {} }
            ]
          },
          {
            "remarks": "NL-Amsterdam-2",
            "outbounds": [
              {
                "tag": "proxy",
                "protocol": "trojan",
                "settings": {
                  "servers": [{ "address": "198.51.100.20", "port": 8443, "password": "secretpw" }]
                },
                "streamSettings": {
                  "network": "ws",
                  "security": "tls",
                  "tlsSettings": { "serverName": "nl.example.com" },
                  "wsSettings": { "path": "/ws", "headers": { "Host": "nl.example.com" } }
                }
              },
              { "tag": "direct", "protocol": "freedom", "settings": {} }
            ]
          }
        ]
    """.trimIndent()

    @Test
    fun xrayJsonRemarksAreNotReplacedByProxyTag() {
        val configs = SubParser.extractConfigLines(xrayJsonSub)
        assertEquals(2, configs.size)
        assertEquals(
            listOf("DE-Frankfurt-1", "NL-Amsterdam-2"),
            configs.map { SubParser.extractRemark(it) },
        )
        // Data the click/connect handler needs must be valid.
        for (raw in configs) {
            val details = SubParser.parseConfig(raw)
            assertNotNull(details)
            assertTrue(details!!.host.isNotEmpty())
            assertTrue(details.port in 1..65535)
            assertNotNull(XrayConfigBuilder.buildOutbound(details, "proxy"))
        }
    }

    @Test
    fun singboxNamedTagStillWinsAndGenericTagIsNotAName() {
        val singbox = """
            {
              "outbounds": [
                {
                  "type": "vless", "tag": "SB-DE",
                  "server": "203.0.113.55", "server_port": 443,
                  "uuid": "22222222-2222-2222-2222-222222222222",
                  "tls": { "enabled": true, "server_name": "sb.example.com" }
                },
                {
                  "type": "trojan", "tag": "proxy",
                  "server": "203.0.113.56", "server_port": 443,
                  "password": "pw",
                  "tls": { "enabled": true, "server_name": "sb2.example.com" }
                }
              ]
            }
        """.trimIndent()
        val configs = SubParser.extractConfigLines(singbox)
        assertEquals(2, configs.size)
        assertEquals("SB-DE", SubParser.extractRemark(configs[0]))
        // Generic tag must not surface as the name; UI falls back to host.
        assertEquals("", SubParser.extractRemark(configs[1]))
    }

    @Test
    fun cachedProxyFragmentIsTreatedAsUnnamed() {
        // Configs cached by the buggy version carry "#proxy" as fragment.
        val cached = "vless://11111111-1111-1111-1111-111111111111@203.0.113.10:443" +
            "?encryption=none&security=tls&sni=example.com&type=tcp#proxy"
        assertEquals("", SubParser.extractRemark(cached))
    }

    @Test
    fun sameOutboundDifferentRemarksKeepsBothRows() {
        // Same server/uuid/params, only the remark differs. These produce
        // distinct raw configs that share a dedupKey, which is exactly why
        // the private-sub LazyColumn must not key rows by dedupKey alone
        // (duplicate keys crash Compose composition).
        fun entry(remark: String) = """
            {
              "remarks": "$remark",
              "outbounds": [{
                "tag": "proxy", "protocol": "vless",
                "settings": { "vnext": [{
                  "address": "203.0.113.10", "port": 443,
                  "users": [{ "id": "11111111-1111-1111-1111-111111111111", "encryption": "none" }]
                }] },
                "streamSettings": { "network": "tcp", "security": "tls",
                  "tlsSettings": { "serverName": "example.com" } }
              }]
            }
        """.trimIndent()
        val configs = SubParser.extractConfigLines("[${entry("DE-1")},${entry("DE-2")}]")
        assertEquals(2, configs.size)
        assertEquals(listOf("DE-1", "DE-2"), configs.map { SubParser.extractRemark(it) })
        val keys = configs.map { SubParser.parseConfig(it)!!.dedupKey() }
        assertEquals(keys[0], keys[1]) // shared dedupKey: row keys must add index/raw
    }

    @Test
    fun unsupportedManualConfigIsNotBuildableForConnect() {
        // Parseable but unsupported by the bundled Xray builder (net "http").
        // The private-sub connect click must guard on buildOutbound instead of
        // handing this to the native core.
        val raw = "vless://11111111-1111-1111-1111-111111111111@203.0.113.10:443" +
            "?encryption=none&security=tls&sni=example.com&type=http#H2-Only"
        val details = SubParser.parseConfig(raw)
        assertNotNull(details)
        assertNull(XrayConfigBuilder.buildOutbound(details!!, "proxy"))

        val okRaw = "vless://11111111-1111-1111-1111-111111111111@203.0.113.10:443" +
            "?encryption=none&security=tls&sni=example.com&type=tcp#OK"
        val okDetails = SubParser.parseConfig(okRaw)
        assertNotNull(okDetails)
        assertNotNull(XrayConfigBuilder.buildOutbound(okDetails!!, "proxy"))
    }
}
