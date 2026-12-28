package app.subscanner.android

import app.subscanner.android.core.ImportDetector
import app.subscanner.android.core.ImportKind
import app.subscanner.android.core.SubFetcher
import app.subscanner.android.core.SubParser
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

/** Regression tests for the 1.3.0 audit fixes (SSRF, caps, merged extraction, dedup). */
class AuditFixTests {

    private val vless =
        "vless://11111111-1111-1111-1111-111111111111@example.com:443?encryption=none&security=tls&type=tcp#DE-1"

    // ---- SSRF: subscription URL validation ----

    @Test
    fun blockedSubscriptionUrls() {
        val blocked = listOf(
            "http://127.0.0.1/sub",
            "http://127.0.0.1:8080/sub?token=x",
            "https://10.0.0.5/sub",
            "http://192.168.1.1/admin",
            "http://172.16.0.9/sub",
            "http://169.254.169.254/latest/meta-data/",
            "http://100.64.1.2/sub",
            "http://0.0.0.0/sub",
            "http://localhost/sub",
            "http://localhost./sub",
            "https://foo.localhost/sub",
            "http://router.local/sub",
            "http://[::1]/sub",
            "http://[fe80::1]/sub",
            "http://[fd00::1]/sub",
            "http://[::ffff:127.0.0.1]/sub",
            "http://[::ffff:7f00:1]/sub",
            "http://2130706433/sub", // 127.0.0.1 as one decimal number
            "http://0177.0.0.1/sub", // octal
            "http://0x7f000001/sub", // hex
            "http://127.1/sub", // inet_aton short form
            "http://3232235521/sub", // 192.168.0.1 decimal
            "ftp://example.com/sub",
            "file:///etc/passwd",
            "https:///sub",
            "not a url",
        )
        for (url in blocked) {
            assertTrue("expected blocked: $url", SubParser.isBlockedSubscriptionUrl(url))
            assertTrue("expected blocked: $url", SubFetcher.isBlockedSubscriptionUrl(url))
        }
    }

    @Test
    fun publicSubscriptionUrlsPass() {
        val allowed = listOf(
            "https://example.com/sub?token=abc",
            "http://sub.example.org:8080/list.txt",
            "https://raw.githubusercontent.com/owner/repo/main/sub.txt",
            "https://8.8.8.8/sub",
            "https://[2606:4700:4700::1111]/sub",
            "https://example.com./sub",
        )
        for (url in allowed) {
            assertFalse("expected allowed: $url", SubParser.isBlockedSubscriptionUrl(url))
        }
    }

    @Test
    fun privateHostEncodings() {
        assertTrue(SubParser.isPrivateOrLoopbackHost("localhost."))
        assertTrue(SubParser.isPrivateOrLoopbackHost("2130706433"))
        assertTrue(SubParser.isPrivateOrLoopbackHost("::ffff:10.0.0.1"))
        assertTrue(SubParser.isPrivateOrLoopbackHost("64:ff9b::a9fe:a9fe")) // NAT64 -> 169.254.169.254
        assertFalse(SubParser.isPrivateOrLoopbackHost("example.com"))
        assertFalse(SubParser.isPrivateOrLoopbackHost("203.0.113.30"))
        assertFalse(SubParser.isPrivateOrLoopbackHost("2606:4700:4700::1111"))
    }

    @Test
    fun subscriptionUrlExtractionDropsLanUrls() {
        val urls = SubParser.extractSubscriptionUrls(
            "http://127.0.0.1:8080/sub\nhttps://example.com/sub\nhttp://2130706433/x",
        )
        assertEquals(listOf("https://example.com/sub"), urls)
    }

    @Test
    fun urlRedactionKeepsOnlySchemeAndHost() {
        val redacted = SubFetcher.redactUrlForLog(
            "https://user:pass@panel.example.com:8443/sub/SECRETTOKEN?token=abc#frag",
        )
        assertEquals("https://panel.example.com:8443/…", redacted)
        assertFalse(redacted.contains("SECRETTOKEN"))
        val inText = SubFetcher.redactUrlsInText(
            "failed https://panel.example.com/sub/SECRETTOKEN?x=1 end",
        )
        assertFalse(inText.contains("SECRETTOKEN"))
        assertTrue(inText.contains("panel.example.com"))
    }

    // ---- Merged extraction: SIP008 / Clash / Base64 / mixed ----

    private val sip008 = """
        {"version": 1, "servers": [
          {"remarks": "SS One", "server": "203.0.113.5", "server_port": 8388,
           "method": "aes-256-gcm", "password": "pw123"}
        ]}
    """.trimIndent()

    @Test
    fun fetchPathExtractsSip008() {
        val lines = SubParser.extractConfigLines(sip008)
        assertEquals(1, lines.size)
        assertTrue(lines.first().startsWith("ss://"))
    }

    @Test
    fun base64WrappedSip008AndClash() {
        val b64Sip = Base64.getEncoder().encodeToString(sip008.toByteArray(Charsets.UTF_8))
        assertEquals(1, SubParser.extractConfigLines(b64Sip).size)
        assertEquals(ImportKind.BASE64_BUNDLE, ImportDetector.detect(b64Sip).kind)
        assertEquals(1, ImportDetector.detect(b64Sip).configLines.size)

        val clash = """
            proxies:
              - name: CL-1
                type: trojan
                server: example.org
                port: 8443
                password: pw1
                sni: example.org
        """.trimIndent()
        val b64Clash = Base64.getEncoder().encodeToString(clash.toByteArray(Charsets.UTF_8))
        val lines = SubParser.extractConfigLines(b64Clash)
        assertEquals(1, lines.size)
        assertTrue(lines.first().startsWith("trojan://"))
    }

    @Test
    fun mixedPlainAndClashMerges() {
        val mixed = """
            $vless
            proxies:
              - name: CL-1
                type: trojan
                server: example.org
                port: 8443
                password: pw1
                sni: example.org
        """.trimIndent()
        val lines = SubParser.extractConfigLines(mixed)
        assertEquals(2, lines.size)
        assertTrue(lines.any { it.startsWith("vless://") })
        assertTrue(lines.any { it.startsWith("trojan://") })
    }

    @Test
    fun mixedPlainAndBase64LineMerges() {
        val trojan = "trojan://secretpw@example.org:8443?security=tls#NL-1"
        val b64Line = Base64.getEncoder().encodeToString(trojan.toByteArray(Charsets.UTF_8))
        val lines = SubParser.extractConfigLines("$vless\n$b64Line")
        assertEquals(2, lines.size)
    }

    @Test
    fun deeplyNestedJsonDoesNotCrash() {
        val hostile = "[".repeat(50_000) + "]".repeat(50_000)
        assertTrue(SubParser.extractConfigLines(hostile).isEmpty())
        assertEquals(ImportKind.UNKNOWN, ImportDetector.detect(hostile).kind)
    }

    // ---- Caps + cancellation ----

    @Test
    fun extractionCap() {
        val body = buildString {
            for (i in 0 until SubParser.MAX_EXTRACTED_CONFIGS + 5) {
                append("vless://11111111-1111-1111-1111-111111111111@h$i.example.com:443?security=tls#n$i\n")
            }
        }
        val result = SubParser.extractConfigLinesDetailed(body)
        assertEquals(SubParser.MAX_EXTRACTED_CONFIGS, result.lines.size)
        assertTrue(result.truncated)
    }

    @Test
    fun deduplicateHonoursCancellation() {
        try {
            SubParser.deduplicate(listOf(vless), isCancelled = { true })
            fail("expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
    }

    // ---- Dedup key includes behavior fields ----

    @Test
    fun dedupKeyDistinguishesBehaviorFields() {
        fun keyOf(raw: String) = SubParser.parseConfig(raw)!!.dedupKey()
        val base =
            "vless://11111111-1111-1111-1111-111111111111@example.com:443?security=reality&pbk=KEY&sid=ab&type=tcp"
        assertNotEquals(keyOf(base), keyOf("$base&flow=xtls-rprx-vision"))
        assertNotEquals(keyOf(base), keyOf(base.replace("sid=ab", "sid=cd")))
        assertNotEquals(keyOf("$base&spx=%2F"), keyOf(base))
        assertNotEquals(keyOf("$base&alpn=h2"), keyOf(base))
        val ws =
            "vless://11111111-1111-1111-1111-111111111111@example.com:443?security=tls&type=ws&path=%2Fws"
        assertNotEquals(keyOf("$ws&host=a.example.com"), keyOf("$ws&host=b.example.com"))
        val grpc =
            "vless://11111111-1111-1111-1111-111111111111@example.com:443?security=tls&type=grpc"
        assertNotEquals(keyOf("$grpc&serviceName=svc1"), keyOf("$grpc&serviceName=svc2"))
        val ssA = SubParser.parseConfig(
            "ss://${Base64.getUrlEncoder().withoutPadding().encodeToString("aes-256-gcm:pw".toByteArray())}@example.com:8388",
        )!!
        val ssB = SubParser.parseConfig(
            "ss://${Base64.getUrlEncoder().withoutPadding().encodeToString("chacha20-ietf-poly1305:pw".toByteArray())}@example.com:8388",
        )!!
        assertNotEquals(ssA.dedupKey(), ssB.dedupKey())
        // Same behavior, different remark: same key.
        assertEquals(keyOf("$base#A"), keyOf("$base#B"))
    }

    // ---- Trojan implicit TLS, hy2 default port, query param case ----

    @Test
    fun clashTrojanImplicitTls() {
        val noTlsField = """
            proxies:
              - name: T1
                type: trojan
                server: example.org
                port: 8443
                password: pw1
                sni: example.org
        """.trimIndent()
        val node = SubParser.parseConfig(SubParser.extractConfigLines(noTlsField).first())
        assertNotNull(node)
        assertEquals("tls", node!!.security)

        val explicitOff = noTlsField.replace("sni: example.org", "tls: false\n                sni: example.org")
        val offNode = SubParser.parseConfig(SubParser.extractConfigLines(explicitOff).first())
        assertEquals("none", offNode!!.security)
    }

    @Test
    fun hy2DefaultPort443() {
        val node = SubParser.parseConfig("hy2://secretpw@example.com?sni=example.com#H1")
        assertNotNull(node)
        assertEquals(443, node!!.port)
        assertEquals("hysteria2", node.protocol)

        val clash = """
            proxies:
              - name: H1
                type: hysteria2
                server: example.org
                password: pw1
                sni: example.org
        """.trimIndent()
        val clashNode = SubParser.parseConfig(SubParser.extractConfigLines(clash).first())
        assertEquals(443, clashNode!!.port)
    }

    @Test
    fun queryParamsCaseInsensitive() {
        val node = SubParser.parseConfig(
            "vless://11111111-1111-1111-1111-111111111111@example.com:443" +
                "?Security=TLS&Type=WS&SNI=cdn.example.com&Host=cdn.example.com&Path=%2Fws",
        )
        assertNotNull(node)
        assertEquals("tls", node!!.security)
        assertEquals("ws", node.net)
        assertEquals("cdn.example.com", node.sni)
        assertEquals("cdn.example.com", node.hostHeader)
        assertEquals("/ws", node.path)
    }
}
