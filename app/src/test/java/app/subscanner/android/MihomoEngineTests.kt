package app.subscanner.android

import app.subscanner.android.core.EngineSupport
import app.subscanner.android.core.ImportDetector
import app.subscanner.android.core.ImportKind
import app.subscanner.android.core.MihomoConfigBuilder
import app.subscanner.android.core.SubParser
import app.subscanner.android.core.VpnEngine
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.vpn.EngineSwitchPlan
import app.subscanner.android.vpn.EngineSwitchPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class MihomoEngineTests {

    private fun b64(s: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray(Charsets.UTF_8))

    @Test
    fun parseTuic() {
        val d = SubParser.parseConfig(
            "tuic://11111111-2222-3333-4444-555555555555:secret@example.com:443" +
                "?sni=example.com&alpn=h3&congestion-controller=bbr&udp-relay-mode=native#node",
        )
        assertNotNull(d)
        assertEquals("tuic", d!!.protocol)
        assertEquals("11111111-2222-3333-4444-555555555555", d.uuid)
        assertEquals("secret", d.password)
        assertEquals("bbr", d.extras["congestion-controller"])
        assertTrue(EngineSupport.isMihomoOnly(d))
        assertTrue(EngineSupport.isUdpNative(d))
        val proxy = MihomoConfigBuilder.buildProxy(d, "node-0")!!
        assertEquals("tuic", proxy.getString("type"))
        assertEquals("bbr", proxy.getString("congestion-controller"))
    }

    @Test
    fun parseAnytls() {
        val d = SubParser.parseConfig("anytls://secret@example.com:8443?sni=example.com&insecure=1")
        assertNotNull(d)
        assertEquals("anytls", d!!.protocol)
        assertTrue(d.skipCertVerify)
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertEquals("anytls", proxy.getString("type"))
        assertTrue(proxy.getBoolean("skip-cert-verify"))
    }

    @Test
    fun parseWireGuardUriAndConf() {
        val priv = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        val pub = Base64.getEncoder().encodeToString(ByteArray(32) { 2 })
        val uri = "wireguard://${java.net.URLEncoder.encode(priv, "UTF-8")}@example.com:51820" +
            "?publicKey=${java.net.URLEncoder.encode(pub, "UTF-8")}&address=172.16.0.2/32"
        val d = SubParser.parseConfig(uri)
        assertNotNull(d)
        assertEquals("wireguard", d!!.protocol)
        assertEquals(priv, d.extras["private-key"])
        assertEquals(pub, d.extras["public-key"])
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertEquals("wireguard", proxy.getString("type"))
        assertEquals("172.16.0.2/32", proxy.getString("ip"))

        val conf = """
            [Interface]
            PrivateKey = $priv
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = $pub
            AllowedIPs = 0.0.0.0/0, ::/0
            Endpoint = example.com:51820
            PersistentKeepalive = 25
        """.trimIndent()
        val detected = ImportDetector.detect(conf, fileNameHint = "wg.conf")
        assertEquals(ImportKind.WIREGUARD_CONF, detected.kind)
        assertTrue(detected.isUsable)
        assertEquals(1, detected.configLines.size)
        val fromConf = SubParser.parseConfig(detected.configLines.first())
        assertNotNull(fromConf)
        assertEquals("wireguard", fromConf!!.protocol)
        assertEquals("example.com", fromConf.host)
        assertEquals(51820, fromConf.port)
        assertEquals("25", fromConf.extras["persistent-keepalive"])
    }

    @Test
    fun parseSsr() {
        val inner = "example.com:8388:auth_aes128_md5:aes-256-cfb:tls1.2_ticket_auth:" +
            b64("secret") + "/?obfsparam=" + b64("obfs-host") + "&remarks=" + b64("node")
        val d = SubParser.parseConfig("ssr://${b64(inner)}")
        assertNotNull(d)
        assertEquals("ssr", d!!.protocol)
        assertEquals("aes-256-cfb", d.method)
        assertEquals("secret", d.password)
        assertEquals("auth_aes128_md5", d.extras["protocol"])
        assertEquals("obfs-host", d.extras["obfs-param"])
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertEquals("ssr", proxy.getString("type"))
    }

    @Test
    fun parseMieru() {
        val d = SubParser.parseConfig(
            "mieru://user:secret@example.com:8964?transport=UDP&multiplexing=MULTIPLEXING_LOW",
        )
        assertNotNull(d)
        assertEquals("mieru", d!!.protocol)
        assertEquals("user", d.username)
        assertEquals("secret", d.password)
        assertTrue(EngineSupport.isUdpNative(d))
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertEquals("UDP", proxy.getString("transport"))
    }

    @Test
    fun clashYamlMihomoTypes() {
        val yaml = """
            proxies:
              - name: tuic-node
                type: tuic
                server: example.com
                port: 443
                uuid: 11111111-2222-3333-4444-555555555555
                password: secret
                sni: example.com
                congestion-controller: bbr
              - name: anytls-node
                type: anytls
                server: example.org
                port: 8443
                password: secret2
                sni: example.org
        """.trimIndent()
        val lines = SubParser.extractConfigLines(yaml)
        assertEquals(2, lines.size)
        val protocols = lines.mapNotNull { SubParser.parseConfig(it)?.protocol }.toSet()
        assertEquals(setOf("tuic", "anytls"), protocols)
    }

    @Test
    fun deduplicateKeepsMihomoOnlyNodes() {
        val tuic = "tuic://11111111-2222-3333-4444-555555555555:secret@example.com:443?sni=example.com"
        val nodes = SubParser.deduplicate(listOf(tuic, tuic))
        assertEquals(1, nodes.size)
        assertEquals("tuic", nodes.first().details.protocol)
    }

    @Test
    fun sharedProtocolsBuildForMihomo() {
        val vless = SubParser.parseConfig(
            "vless://11111111-1111-1111-1111-111111111111@example.com:443" +
                "?encryption=none&security=reality&sni=example.com&fp=chrome" +
                "&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=abcd&flow=xtls-rprx-vision&type=tcp",
        )!!
        val proxy = MihomoConfigBuilder.buildProxy(vless, "n")!!
        assertEquals("vless", proxy.getString("type"))
        assertTrue(proxy.getBoolean("tls"))
        assertEquals(
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            proxy.getJSONObject("reality-opts").getString("public-key"),
        )
        assertTrue(EngineSupport.supports(VpnEngine.XRAY, vless))
        assertTrue(EngineSupport.supports(VpnEngine.MIHOMO, vless))
        assertFalse(EngineSupport.isMihomoOnly(vless))
    }

    @Test
    fun mihomoOnlyNodeForcesMihomoEngine() {
        val tuic = SubParser.parseConfig(
            "tuic://11111111-2222-3333-4444-555555555555:secret@example.com:443",
        )!!
        assertEquals(
            VpnEngine.MIHOMO,
            EngineSupport.effectiveEngine(VpnEngine.XRAY, tuic),
        )
        assertFalse(EngineSupport.supports(VpnEngine.XRAY, tuic))
        assertTrue(EngineSupport.supports(VpnEngine.MIHOMO, tuic))
    }

    @Test
    fun buildConfigListenersPinnedPerNode() {
        val a = SubParser.parseConfig(
            "tuic://11111111-2222-3333-4444-555555555555:secret@example.com:443",
        )!!
        val b = SubParser.parseConfig("anytls://secret@example.org:8443")!!
        val json = MihomoConfigBuilder.buildConfig(listOf(31001 to a, 31002 to b))
        assertNotNull(json)
        val root = JSONObject(json!!)
        assertEquals("global", root.getString("mode"))
        assertEquals(2, root.getJSONArray("proxies").length())
        val listeners = root.getJSONArray("listeners")
        assertEquals(2, listeners.length())
        assertEquals("node-0", listeners.getJSONObject(0).getString("proxy"))
        assertEquals(31001, listeners.getJSONObject(0).getInt("port"))
        assertEquals("node-1", listeners.getJSONObject(1).getString("proxy"))
    }

    @Test
    fun engineSwitchMatrixThreeEngines() {
        for (active in VpnEngine.values()) {
            for (target in VpnEngine.values()) {
                val expected = if (active == target) {
                    EngineSwitchPlan.SETTING_ONLY
                } else {
                    EngineSwitchPlan.SWITCH_LIVE
                }
                assertEquals(
                    "$active -> $target",
                    expected,
                    EngineSwitchPolicy.decideForEngine(VpnStatus.CONNECTED, active, target),
                )
                assertEquals(
                    EngineSwitchPlan.SETTING_ONLY,
                    EngineSwitchPolicy.decideForEngine(VpnStatus.DISCONNECTED, active, target),
                )
            }
        }
    }

    /**
     * Regression (1.3.8 device failure): mihomo parses the config as YAML.
     * org.json escapes the sequence `</` as `<\/` (an XSS guard), but `\/`
     * is not a YAML escape — the core died with
     * "Parse config error: yaml: found unknown escape character".
     * The emitted config must be YAML-safe JSON: no `\/` anywhere, and
     * every nasty string must round-trip byte-exact.
     */
    @Test
    fun configEscapingIsYamlSafe() {
        val nastyPath = "/</ws>\\d+\\s\\w\"quoted\"\nline2\t🇩🇪:x"
        val d = app.subscanner.android.core.NodeDetails(
            protocol = "vless",
            host = "example.com",
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            net = "ws",
            security = "tls",
            sni = "sni</example>.com",
            hostHeader = "host\\d\\s\\w.example.com",
            path = nastyPath,
            fp = "chrome",
            alpn = "h2,http/1.1",
        )
        val json = MihomoConfigBuilder.buildConfig(listOf(31001 to d))!!
        assertFalse("config must not contain the YAML-invalid escape \\/", json.contains("\\/"))
        val proxy = JSONObject(json).getJSONArray("proxies").getJSONObject(0)
        assertEquals("sni</example>.com", proxy.getString("servername"))
        val wsOpts = proxy.getJSONObject("ws-opts")
        assertEquals(nastyPath, wsOpts.getString("path"))
        assertEquals(
            "host\\d\\s\\w.example.com",
            wsOpts.getJSONObject("headers").getString("Host"),
        )
    }

    @Test
    fun configEscapingCoversPasswordsAndControlChars() {
        val pw = "p</a>ss\\word\"'\r\n🇩🇪"
        val d = app.subscanner.android.core.NodeDetails(
            protocol = "trojan",
            host = "example.com",
            port = 443,
            password = pw,
            security = "tls",
            sni = "example.com",
        )
        val json = MihomoConfigBuilder.buildConfig(
            listOf(31001 to d),
            customDohUrl = "https://example.com/dns-query?x=</y>",
        )!!
        assertFalse(json.contains("\\/"))
        // No raw control characters inside the emitted document.
        assertTrue(json.none { it.code < 0x20 })
        val root = JSONObject(json)
        assertEquals(
            pw,
            root.getJSONArray("proxies").getJSONObject(0).getString("password"),
        )
        // Plain-IP nameserver first, DoH second (perf: filtered DoH
        // must not stall lookups); the DoH URL still round-trips.
        assertEquals(
            "https://example.com/dns-query?x=</y>",
            root.getJSONObject("dns").getJSONArray("nameserver").getString(1),
        )
    }

    @Test
    fun unsupportedProtocolRejected() {
        val d = SubParser.parseConfig("tuic://onlyuuid@example.com:443")
        // No password pair -> mihomo cannot run it.
        assertTrue(d == null || MihomoConfigBuilder.buildProxy(d, "n") == null)
        assertNull(SubParser.parseConfig("unknown://x@example.com:443"))
    }

    @Test
    fun fakeSniVcnMapsToNameCertVerify() {
        // 1.3.9 device failure: SNI graphs.4cdn.de, cert for *.google.com,
        // link carries vcn=www.google.com. Xray maps vcn to
        // verifyPeerCertByName; mihomo needs name-cert-verify or every
        // dial dies with an x509 name mismatch.
        val d = SubParser.parseConfig(
            "vless://11111111-1111-1111-1111-111111111111@node.example.ir:8080" +
                "?encryption=none&security=tls&type=tcp&sni=graphs.4cdn.de" +
                "&vcn=www.google.com&fp=chrome",
        )!!
        assertEquals("www.google.com", d.vcn)
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertEquals("graphs.4cdn.de", proxy.getString("servername"))
        assertEquals("www.google.com", proxy.getString("name-cert-verify"))
        // Trojan carries it too.
        val t = SubParser.parseConfig(
            "trojan://secret@node.example.ir:443?security=tls&type=tcp" +
                "&sni=graphs.4cdn.de&vcn=www.google.com",
        )!!
        assertEquals(
            "www.google.com",
            MihomoConfigBuilder.buildProxy(t, "n")!!.getString("name-cert-verify"),
        )
    }

    @Test
    fun clashImportKeepsNameCertVerifyAndFingerprint() {
        val yaml = """
            proxies:
              - name: fake-sni
                type: vless
                server: node.example.ir
                port: 8080
                uuid: 11111111-1111-1111-1111-111111111111
                tls: true
                servername: graphs.4cdn.de
                name-cert-verify: www.google.com
                fingerprint: abababababababababababababababababababababababababababababababab
                skip-cert-verify: true
        """.trimIndent()
        val lines = SubParser.extractConfigLines(yaml)
        assertEquals(1, lines.size)
        val d = SubParser.parseConfig(lines.first())!!
        assertEquals("www.google.com", d.vcn)
        assertEquals("abababababababababababababababababababababababababababababababab", d.pcs)
        assertTrue(d.skipCertVerify)
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertEquals("www.google.com", proxy.getString("name-cert-verify"))
    }

    @Test
    fun pbkLinkWithTlsSecurityIsReality() {
        // 1.4.0 device failure shape: panel link says security=tls but
        // carries pbk/sid (REALITY inbound, fake SNI). Plain TLS gets
        // forwarded to the dest site and dies x509; reality-opts must
        // be sent.
        val d = SubParser.parseConfig(
            "vless://11111111-1111-1111-1111-111111111111@node.example.ir:8080" +
                "?encryption=none&security=tls&type=tcp&sni=graphs.4cdn.de" +
                "&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=abcd&fp=chrome",
        )!!
        assertEquals("reality", d.security)
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertTrue(proxy.getBoolean("tls"))
        assertEquals(
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            proxy.getJSONObject("reality-opts").getString("public-key"),
        )
        assertEquals("abcd", proxy.getJSONObject("reality-opts").getString("short-id"))
    }

    @Test
    fun builderEmitsRealityOptsFromPbkAlone() {
        // Defense in depth: details built without the parser (security
        // still tls) must still get reality-opts + a uTLS fingerprint.
        val d = app.subscanner.android.core.NodeDetails(
            protocol = "vless", host = "node.example.ir", port = 8080,
            uuid = "11111111-1111-1111-1111-111111111111",
            security = "tls", sni = "graphs.4cdn.de", fp = "",
            pbk = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", sid = "abcd",
        )
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertTrue(proxy.has("reality-opts"))
        assertEquals("chrome", proxy.getString("client-fingerprint"))
    }

    @Test
    fun pcsBase64PinNormalizesToHex() {
        // Base64 pin (sing-box style) of 32 zero bytes; mihomo
        // fingerprint is hex-only and dies on Base64 input.
        val b64 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val d = SubParser.parseConfig(
            "vless://11111111-1111-1111-1111-111111111111@node.example.ir:8080" +
                "?encryption=none&security=tls&type=tcp&sni=graphs.4cdn.de" +
                "&pcs=" + java.net.URLEncoder.encode(b64, "UTF-8"),
        )!!
        assertEquals("0".repeat(64), d.pcs)
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertEquals("0".repeat(64), proxy.getString("fingerprint"))
        // Colon-separated uppercase hex also normalizes.
        assertEquals(
            "ab".repeat(32),
            SubParser.normalizeCertPin(("AB:".repeat(31) + "AB")),
        )
        assertEquals("", SubParser.normalizeCertPin("not-a-pin"))
    }

    private val realityUuid = "11111111-1111-1111-1111-111111111111"
    private val realityPbk = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

    @Test
    fun htmlEscapedQueryKeepsRealityKey() {
        // &amp;-escaped panel links renamed pbk to "amp;pbk" and the
        // node dialed plain TLS into the REALITY dest (x509 mismatch).
        val d = SubParser.parseConfig(
            "vless://$realityUuid@node.example.ir:8080?security=reality" +
                "&amp;sni=graphs.4cdn.de&amp;fp=chrome&amp;pbk=$realityPbk&amp;sid=abcd" +
                "&amp;flow=xtls-rprx-vision&amp;type=tcp",
        )!!
        assertEquals("reality", d.security)
        assertEquals(realityPbk, d.pbk)
        assertEquals("abcd", d.sid)
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertEquals(realityPbk, proxy.getJSONObject("reality-opts").getString("public-key"))
    }

    @Test
    fun duplicateQueryKeysPreferNonEmpty() {
        val d = SubParser.parseConfig(
            "vless://$realityUuid@node.example.ir:8080?security=tls&pbk=" +
                "&sni=graphs.4cdn.de&pbk=$realityPbk&sid=&sid=abcd&type=tcp",
        )!!
        assertEquals(realityPbk, d.pbk)
        assertEquals("abcd", d.sid)
        assertEquals("reality", d.security)
    }

    @Test
    fun realityKeyEncodingsNormalize() {
        // Standard base64 with padding and hex forms of 32 zero bytes.
        val std = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val d1 = SubParser.parseConfig(
            "vless://$realityUuid@node.example.ir:8080?security=reality&sni=x.example" +
                "&pbk=" + java.net.URLEncoder.encode(std, "UTF-8") + "&type=tcp",
        )!!
        assertEquals(realityPbk, d1.pbk)
        assertNotNull(MihomoConfigBuilder.buildProxy(d1, "n"))
        val d2 = SubParser.parseConfig(
            "vless://$realityUuid@node.example.ir:8080?security=reality&sni=x.example" +
                "&pbk=" + "00".repeat(32) + "&type=tcp",
        )!!
        assertEquals(realityPbk, d2.pbk)
        assertTrue(SubParser.isValidRealityKey(realityPbk))
        assertFalse(SubParser.isValidRealityKey("not-a-key"))
    }

    @Test
    fun invalidRealityShapeRefusedNotFatal() {
        // A malformed pbk/sid must refuse the node, not emit a config
        // mihomo rejects wholesale (killing a scanner batch).
        val badPbk = app.subscanner.android.core.NodeDetails(
            protocol = "vless", host = "node.example.ir", port = 8080,
            uuid = realityUuid, security = "reality", sni = "x.example",
            pbk = "!!!invalid!!!", sid = "abcd",
        )
        assertNull(MihomoConfigBuilder.buildProxy(badPbk, "n"))
        val badSid = badPbk.copy(pbk = realityPbk, sid = "xyz")
        assertNull(MihomoConfigBuilder.buildProxy(badSid, "n"))
        val longSid = badPbk.copy(pbk = realityPbk, sid = "ab".repeat(16))
        assertNull(MihomoConfigBuilder.buildProxy(longSid, "n"))
        // Uppercase sid normalizes instead of failing auth.
        val upperSid = badPbk.copy(pbk = realityPbk, sid = "ABCD")
        val proxy = MihomoConfigBuilder.buildProxy(upperSid, "n")!!
        assertEquals("abcd", proxy.getJSONObject("reality-opts").getString("short-id"))
    }

    @Test
    fun fingerprintSanitizedAndSpiderXEmitted() {
        val d = app.subscanner.android.core.NodeDetails(
            protocol = "vless", host = "node.example.ir", port = 8080,
            uuid = realityUuid, security = "reality", sni = "graphs.4cdn.de",
            fp = "Chrome", pbk = realityPbk, sid = "abcd", spx = "/spider",
            alpn = "h2,http/1.1", flow = "xtls-rprx-vision",
        )
        val proxy = MihomoConfigBuilder.buildProxy(d, "n")!!
        assertEquals("chrome", proxy.getString("client-fingerprint"))
        assertEquals("/spider", proxy.getJSONObject("reality-opts").getString("spider-x"))
        // Reality ClientHello carries no ALPN, matching Xray.
        assertFalse(proxy.has("alpn"))
    }

    @Test
    fun perfConfigShape() {
        val d = SubParser.parseConfig(
            "vless://$realityUuid@node.example.ir:8080?security=reality" +
                "&sni=graphs.4cdn.de&pbk=$realityPbk&sid=abcd&type=tcp",
        )!!
        val cfg = JSONObject(MihomoConfigBuilder.buildConfig(listOf(23100 to d))!!)
        assertTrue(cfg.getBoolean("tcp-concurrent"))
        assertEquals("off", cfg.getString("find-process-mode"))
        assertTrue(cfg.getBoolean("ipv6"))
        val dns = cfg.getJSONObject("dns")
        assertFalse(dns.getBoolean("ipv6"))
        // Plain-IP nameserver first, DoH second.
        assertEquals("1.1.1.1", dns.getJSONArray("nameserver").getString(0))
    }
}
