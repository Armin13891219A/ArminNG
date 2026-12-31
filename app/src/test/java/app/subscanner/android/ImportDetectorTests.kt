package app.subscanner.android

import app.subscanner.android.core.DelayTestMode
import app.subscanner.android.core.DelayTestType
import app.subscanner.android.core.GeoProbe
import app.subscanner.android.core.ImportDetector
import app.subscanner.android.core.ImportKind
import app.subscanner.android.core.ScanSettings
import app.subscanner.android.core.SubParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** Auto-detection for the unified QR/file/paste import + delay-test settings. */
class ImportDetectorTests {

    private val vless =
        "vless://11111111-1111-1111-1111-111111111111@example.com:443?encryption=none&security=tls&type=tcp#DE-1"
    private val trojan = "trojan://secretpw@example.org:8443?security=tls#NL-1"

    @Test
    fun pureShareLinks() {
        val d = ImportDetector.detect("$vless\n$trojan\n")
        assertEquals(ImportKind.SHARE_LINKS, d.kind)
        assertEquals(2, d.configLines.size)
        assertTrue(d.subscriptionUrls.isEmpty())
        assertNull(d.unsupportedReason)
        assertTrue(d.isUsable)
    }

    @Test
    fun singleQrConfigLink() {
        val d = ImportDetector.detect(vless)
        assertEquals(ImportKind.SHARE_LINKS, d.kind)
        assertEquals(listOf(vless), d.configLines)
    }

    @Test
    fun subscriptionUrlOnly() {
        val d = ImportDetector.detect("https://example.com/sub?token=abc123")
        assertEquals(ImportKind.SUBSCRIPTION_URL, d.kind)
        assertTrue(d.configLines.isEmpty())
        assertEquals(listOf("https://example.com/sub?token=abc123"), d.subscriptionUrls)
        assertTrue(d.isUsable)
    }

    @Test
    fun mixedConfigsAndSubUrl() {
        val d = ImportDetector.detect("$vless\nhttps://example.com/sub")
        assertEquals(1, d.configLines.size)
        assertEquals(listOf("https://example.com/sub"), d.subscriptionUrls)
    }

    @Test
    fun base64Bundle() {
        val body = Base64.getEncoder()
            .encodeToString("$vless\n$trojan".toByteArray(Charsets.UTF_8))
        val d = ImportDetector.detect(body)
        assertEquals(ImportKind.BASE64_BUNDLE, d.kind)
        assertEquals(2, d.configLines.size)
    }

    @Test
    fun commentPrefixedBase64Bundle() {
        val body = Base64.getEncoder()
            .encodeToString(vless.toByteArray(Charsets.UTF_8))
        val d = ImportDetector.detect("#profile-title: Test\n$body")
        assertEquals(ImportKind.BASE64_BUNDLE, d.kind)
        assertEquals(1, d.configLines.size)
    }

    @Test
    fun xrayJsonConfig() {
        val json = """
            [{
              "remarks": "DE-Frankfurt-1",
              "outbounds": [{
                "tag": "proxy",
                "protocol": "vless",
                "settings": {"vnext": [{
                  "address": "203.0.113.10", "port": 443,
                  "users": [{"id": "11111111-1111-1111-1111-111111111111", "encryption": "none"}]
                }]},
                "streamSettings": {"network": "tcp", "security": "tls",
                  "tlsSettings": {"serverName": "example.com"}}
              }]
            }]
        """.trimIndent()
        val d = ImportDetector.detect(json)
        assertEquals(ImportKind.JSON_CONFIG, d.kind)
        assertEquals(1, d.configLines.size)
        assertTrue(d.configLines.first().startsWith("vless://"))
        assertNotNull(SubParser.parseConfig(d.configLines.first()))
    }

    @Test
    fun clashYaml() {
        val yaml = """
            proxies:
              - name: DE-1
                type: trojan
                server: example.org
                port: 8443
                password: secretpw
                tls: true
                sni: example.org
        """.trimIndent()
        val d = ImportDetector.detect(yaml)
        assertEquals(ImportKind.CLASH_YAML, d.kind)
        assertEquals(1, d.configLines.size)
        assertTrue(d.configLines.first().startsWith("trojan://"))
    }

    @Test
    fun sip008ConvertsToSsLinks() {
        val json = """
            {"version": 1, "servers": [
              {"id": "a", "remarks": "SS One", "server": "203.0.113.5",
               "server_port": 8388, "method": "aes-256-gcm", "password": "pw123"},
              {"id": "b", "remarks": "SS Two", "server": "2001:db8::1",
               "server_port": 8389, "method": "chacha20-ietf-poly1305", "password": "pw456",
               "plugin": "obfs-local", "plugin_opts": "obfs=http"}
            ]}
        """.trimIndent()
        val d = ImportDetector.detect(json)
        assertEquals(ImportKind.SIP008, d.kind)
        assertEquals(2, d.configLines.size)
        assertTrue(d.configLines.all { it.startsWith("ss://") })
        val first = SubParser.parseConfig(d.configLines[0])
        assertNotNull(first)
        assertEquals("203.0.113.5", first!!.host)
        assertEquals(8388, first.port)
        assertEquals("aes-256-gcm", first.method)
        assertEquals("SS One", SubParser.extractRemark(d.configLines[0]))
        val second = SubParser.parseConfig(d.configLines[1])
        assertNotNull(second)
        assertEquals("2001:db8::1", second!!.host)
    }

    @Test
    fun wireGuardConfSupportedViaMihomo() {
        val conf = """
            [Interface]
            PrivateKey = YAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=
            Address = 10.0.0.2/32
            DNS = 1.1.1.1

            [Peer]
            PublicKey = HIgo9xNzJMWLKASShiTqIybxZ0U3wGLiUeJ1PKf8ykw=
            AllowedIPs = 0.0.0.0/0
            Endpoint = example.com:51820
        """.trimIndent()
        val d = ImportDetector.detect(conf, fileNameHint = "wg.conf")
        assertEquals(ImportKind.WIREGUARD_CONF, d.kind)
        assertNull(d.unsupportedReason)
        assertEquals(1, d.configLines.size)
        assertTrue(d.isUsable)
    }

    @Test
    fun openVpnProfileUnsupported() {
        val ovpn = """
            client
            dev tun
            proto udp
            remote vpn.example.com 1194
            resolv-retry infinite
            nobind
            persist-key
            persist-tun
            auth-user-pass
            <ca>
            -----BEGIN CERTIFICATE-----
            MIIB
            -----END CERTIFICATE-----
            </ca>
        """.trimIndent()
        val d = ImportDetector.detect(ovpn, fileNameHint = "client.ovpn")
        assertEquals(ImportKind.OPENVPN_PROFILE, d.kind)
        assertNotNull(d.unsupportedReason)
        assertFalse(d.isUsable)
    }

    @Test
    fun plainListWithProse() {
        val d = ImportDetector.detect("here is a config for you:\n$vless\nenjoy!")
        assertEquals(ImportKind.PLAIN_LIST, d.kind)
        assertEquals(1, d.configLines.size)
    }

    @Test
    fun unknownAndBlank() {
        assertEquals(ImportKind.UNKNOWN, ImportDetector.detect("").kind)
        assertEquals(ImportKind.UNKNOWN, ImportDetector.detect("just some words").kind)
        assertFalse(ImportDetector.detect("just some words").isUsable)
        assertEquals(ImportKind.UNKNOWN, ImportDetector.detect("""{"hello": "world"}""").kind)
    }

    @Test
    fun delaySelectionWarmVsCold() {
        // Warm: median for display, best for ranking.
        assertEquals(300 to 200, GeoProbe.selectDelayMs(DelayTestMode.WARM, 900, listOf(200, 400)))
        // Warm with no samples falls back to the cold first-request TTFB.
        assertEquals(900 to 900, GeoProbe.selectDelayMs(DelayTestMode.WARM, 900, emptyList()))
        // Cold: first request only, warm samples ignored.
        assertEquals(900 to 900, GeoProbe.selectDelayMs(DelayTestMode.COLD, 900, listOf(200, 400)))
    }

    @Test
    fun delaySettingsDefaultsAndClamping() {
        val defaults = ScanSettings()
        assertEquals(DelayTestMode.WARM, defaults.delayTestMode)
        assertEquals(DelayTestType.HTTPS, defaults.delayTestType)
        assertEquals(32, defaults.batchTestConcurrency)

        assertEquals(1, ScanSettings(batchTestConcurrency = 0).normalized().batchTestConcurrency)
        assertEquals(1, ScanSettings(batchTestConcurrency = -5).normalized().batchTestConcurrency)
        assertEquals(32, ScanSettings(batchTestConcurrency = 99).normalized().batchTestConcurrency)
        assertEquals(7, ScanSettings(batchTestConcurrency = 7).normalized().batchTestConcurrency)
        // Existing ranges still clamp through the same path.
        assertEquals(160, ScanSettings(concurrency = 500).normalized().concurrency)
        assertEquals(2, ScanSettings(timeoutSec = 1).normalized().timeoutSec)
    }
}
