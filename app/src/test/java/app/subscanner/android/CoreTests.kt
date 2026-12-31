package app.subscanner.android

import app.subscanner.android.core.ConnectProbe
import app.subscanner.android.core.ImportedTextSource
import app.subscanner.android.core.NodeDetails
import app.subscanner.android.core.ParsedNode
import app.subscanner.android.core.PrivateSub
import app.subscanner.android.core.ScanUiState
import app.subscanner.android.core.ResultsExporter
import app.subscanner.android.core.SubFetcher
import app.subscanner.android.core.SubParser
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.XrayConfigBuilder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.util.Base64
import kotlin.io.path.createTempDirectory

class CoreTests {

    @Test
    fun parseVlessRealityTcp() {
        val raw = "vless://11111111-1111-1111-1111-111111111111@203.0.113.10:443" +
            "?encryption=none&flow=xtls-rprx-vision&security=reality&sni=example.com" +
            "&fp=chrome&pbk=AbCdEfGhIjKlMnOpQrStUvWxYz0123456789&sid=a1b2c3d4&type=tcp#DE-Fast"
        val details = SubParser.parseConfig(raw)
        assertNotNull(details)
        assertEquals("vless", details!!.protocol)
        assertEquals("203.0.113.10", details.host)
        assertEquals(443, details.port)
        assertEquals("reality", details.security)
        assertEquals("xtls-rprx-vision", details.flow)
        assertEquals("DE-Fast", SubParser.extractRemark(raw))

        val out = XrayConfigBuilder.buildOutbound(details, "out_0")
        assertNotNull(out)
        val settings = out!!.getJSONObject("settings")
        assertFalse(settings.has("vnext"))
        assertEquals("203.0.113.10", settings.getString("address"))
        assertEquals(443, settings.getInt("port"))
        assertEquals("11111111-1111-1111-1111-111111111111", settings.getString("id"))
        assertEquals("xtls-rprx-vision", settings.getString("flow"))
        val stream = out.getJSONObject("streamSettings")
        assertEquals("raw", stream.getString("network"))
        assertEquals("reality", stream.getString("security"))
        assertEquals("a1b2c3d4", stream.getJSONObject("realitySettings").getString("shortId"))
    }

    @Test
    fun parseVlessXhttpAndOmitsRemovedAllowInsecure() {
        val raw = "vless://22222222-2222-2222-2222-222222222222@198.51.100.20:443" +
            "?type=xhttp&mode=packet-up&path=%2Fxray&host=cdn.example.net&security=tls&sni=cdn.example.net" +
            "&pcs=abababababababababababababababababababababababababababababababab&vcn=cdn.example.net#NL"
        val details = SubParser.parseConfig(raw)!!
        val outDefault = XrayConfigBuilder.buildOutbound(details, "out_0", allowInsecure = false)!!
        val tlsDefault = outDefault.getJSONObject("streamSettings").getJSONObject("tlsSettings")
        assertFalse(tlsDefault.has("allowInsecure"))
        assertEquals("abababababababababababababababababababababababababababababababab", tlsDefault.getString("pinnedPeerCertSha256"))
        assertEquals("cdn.example.net", tlsDefault.getString("verifyPeerCertByName"))
        assertEquals("packet-up", outDefault.getJSONObject("streamSettings").getJSONObject("xhttpSettings").getString("mode"))

        val outOptIn = XrayConfigBuilder.buildOutbound(details, "out_0", allowInsecure = true)!!
        assertFalse(outOptIn.getJSONObject("streamSettings").getJSONObject("tlsSettings").has("allowInsecure"))
    }

    @Test
    fun parseVmessBase64() {
        val json = JSONObject()
            .put("v", "2")
            .put("ps", "US-Node")
            .put("add", "198.51.100.55")
            .put("port", "8443")
            .put("id", "33333333-3333-3333-3333-333333333333")
            .put("aid", "0")
            .put("net", "ws")
            .put("host", "ws.example.org")
            .put("path", "/ws")
            .put("tls", "tls")
            .put("sni", "us.example.org")
        val encoded = Base64.getEncoder().encodeToString(json.toString().toByteArray(Charsets.UTF_8))
        val raw = "vmess://$encoded"
        val details = SubParser.parseConfig(raw)
        assertNotNull(details)
        assertEquals("vmess", details!!.protocol)
        assertEquals("ws", details.net)
        assertEquals("tls", details.security)
        assertEquals("US-Node", SubParser.extractRemark(raw))
        val out = XrayConfigBuilder.buildOutbound(details, "out_1", allowInsecure = false)!!
        val settings = out.getJSONObject("settings")
        assertFalse(settings.has("vnext"))
        assertEquals("198.51.100.55", settings.getString("address"))
        assertEquals("33333333-3333-3333-3333-333333333333", settings.getString("id"))
        val stream = out.getJSONObject("streamSettings")
        assertEquals("ws.example.org", stream.getJSONObject("wsSettings").getString("host"))
        assertFalse(stream.getJSONObject("tlsSettings").has("allowInsecure"))
    }

    @Test
    fun parseShadowsocksSip002AndLegacy() {
        val userB64 = Base64.getEncoder().encodeToString("aes-256-gcm:secretpass".toByteArray())
        val sip = "ss://$userB64@203.0.113.7:8388#SS1"
        val d1 = SubParser.parseConfig(sip)
        assertNotNull(d1)
        assertEquals("shadowsocks", d1!!.protocol)
        assertEquals("aes-256-gcm", d1.method)
        assertEquals("secretpass", d1.password)
        val ssOut = XrayConfigBuilder.buildOutbound(d1, "ss_0")!!
        assertFalse(ssOut.getJSONObject("settings").has("servers"))
        assertEquals("203.0.113.7", ssOut.getJSONObject("settings").getString("address"))

        val fullB64 = Base64.getEncoder().encodeToString("chacha20-ietf-poly1305:pw@203.0.113.8:8389".toByteArray())
        val d2 = SubParser.parseConfig("ss://$fullB64")
        assertNotNull(d2)
        assertEquals(8389, d2!!.port)
    }

    @Test
    fun parseHysteria2DefaultsSecureTls() {
        val raw = "hy2://mypass@203.0.113.9:443?sni=hy.example.com#HY2"
        val details = SubParser.parseConfig(raw)!!
        val out = XrayConfigBuilder.buildOutbound(details, "hy_0")!!
        assertEquals("hysteria", out.getString("protocol"))
        assertFalse(out.getJSONObject("streamSettings").getJSONObject("tlsSettings").has("allowInsecure"))
    }

    @Test
    fun rejectsPrivateHostsWhenEnabledAndExtractsBase64Sub() {
        val subPlain = listOf(
            "trojan://pass@127.0.0.1:443#Local",
            "trojan://pass@192.168.1.5:443#Lan",
            "trojan://pass@203.0.113.20:443?sni=pub.example.com#Pub1",
            "trojan://pass@203.0.113.20:443?sni=pub.example.com#Pub1-Dup",
        ).joinToString("\n")
        val b64 = Base64.getEncoder().encodeToString(subPlain.toByteArray())
        val extracted = SubParser.extractConfigLines(b64)
        assertEquals(4, extracted.size)

        val filtered = SubParser.deduplicate(extracted, skipPrivateHosts = true)
        assertEquals(1, filtered.size)
        assertEquals("203.0.113.20", filtered.first().details.host)
    }

    @Test
    fun githubUrlHelpersAndBatchConfig() {
        assertEquals(
            "https://raw.githubusercontent.com/user/repo/main/sub.txt",
            SubFetcher.toRawGitHubBlobUrl("https://github.com/user/repo/blob/main/sub.txt"),
        )
        assertEquals("barry-far" to "V2ray-config", SubFetcher.matchGitHubRepo("https://github.com/barry-far/V2ray-config"))
        assertNull(SubFetcher.matchGitHubRepo("https://raw.githubusercontent.com/a/b/main/x.txt"))

        val node = SubParser.deduplicate(listOf("trojan://pw@203.0.113.30:443?sni=ex.com#T")).first()
        val batchJson = XrayConfigBuilder.buildBatchConfig(listOf(10808 to node), allowInsecure = false)
        assertNotNull(batchJson)
        val parsed = JSONObject(batchJson!!)
        assertEquals("AsIs", parsed.getJSONObject("routing").getString("domainStrategy"))
        assertEquals(1, parsed.getJSONArray("inbounds").length())
        assertEquals(2, parsed.getJSONArray("outbounds").length()) // out_0 + direct
    }

    @Test
    fun exporterDeduplicatesExitIpAndSanitizesCountryCode() {
        val d = SubParser.parseConfig("trojan://pw@203.0.113.40:443#N")!!
        val working = listOf(
            VerifiedNode("trojan://pw@203.0.113.40:443#Slow", d, 420, "198.51.100.1", "Germany", "de"),
            VerifiedNode("trojan://pw@203.0.113.40:443#Fast", d, 110, "198.51.100.1", "Germany", "DE"),
            VerifiedNode("trojan://pw@203.0.113.41:443#NL1", d, 150, "198.51.100.2", "Netherlands", "../../nl"),
        )
        val groups = ResultsExporter.groupByExitIp(working)
        assertEquals(2, groups.size)
        val de = groups.first { it.code == "DE" }
        assertEquals(1, de.count)
        assertEquals(110, de.bestPingMs)
        assertTrue(groups.any { it.code == "NL" })

        val dir = createTempDirectory("subscanner_test").toFile()
        val unrelated = File(dir, "my_notes.txt").apply { writeText("keep me") }
        try {
            ResultsExporter.writeToAppExports(dir, groups)
            assertTrue(File(dir, "All_Countries.txt").exists())
            assertTrue(File(dir, "by_country/DE.txt").exists())
            assertTrue(File(dir, "by_country/NL.txt").exists())
            // Must never delete unrelated user .txt files!
            assertEquals("keep me", unrelated.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun repoFileSelectionSkipsDuplicateMirrorsAndReportsProgress() {
        val barryEntries = listOf(
            "Sub1.txt" to "https://raw/Sub1.txt",
            "Sub7.txt" to "https://raw/Sub7.txt",
            "All_Configs_Sub.txt" to "https://raw/All_Configs_Sub.txt",
            "All_Configs_base64_Sub.txt" to "https://raw/All_Configs_base64_Sub.txt",
        )
        assertEquals(listOf("https://raw/All_Configs_Sub.txt"), SubFetcher.selectRepoTxtUrls(barryEntries))

        val fallbackEntries = listOf(
            "nodes.txt" to "https://raw/nodes.txt",
            "nodes_base64.txt" to "https://raw/nodes_base64.txt",
        )
        assertEquals(listOf("https://raw/nodes.txt"), SubFetcher.selectRepoTxtUrls(fallbackEntries))

        val lines = List(600) { i -> "trojan://pw@203.0.113.${(i % 200) + 1}:443?sni=ex.com#N$i" }
        var lastDone = 0
        var calls = 0
        // Named onProgress: deduplicate gained trailing isCancelled/onTruncated
        // params in 1.3.0, so a trailing lambda would bind to onTruncated.
        val out = SubParser.deduplicate(
            lines,
            skipPrivateHosts = true,
            onProgress = { done, total ->
                assertEquals(600, total)
                lastDone = done
                calls++
            },
        )
        assertEquals(200, out.size)
        assertEquals(600, lastDone)
        assertTrue(calls >= 3)
    }

    @Test
    fun appUpdaterParsesGitHubManifestAndRelease() {
        val json = """
            {
              "versionCode": 3,
              "versionName": "1.0.2",
              "releaseNotes": "Update test",
              "releaseUrl": "https://github.com/ArminDevA/ArminNG/releases/tag/v1.0.2",
              "apks": {
                "arm64-v8a": {
                  "url": "https://github.com/ArminDevA/ArminNG/releases/download/v1.0.2/ArminNg-1.0.2-arm64-v8a-release.apk",
                  "sha256": "ABCDEF",
                  "sizeBytes": 24000000
                },
                "armeabi-v7a": {
                  "url": "https://evil.example.com/bad.apk",
                  "sha256": "123456",
                  "sizeBytes": 24800000
                }
              }
            }
        """.trimIndent()
        val manifest = app.subscanner.android.core.AppUpdater.parseManifest(json)
        assertNotNull(manifest)
        assertEquals(3, manifest!!.versionCode)
        assertEquals("1.0.2", manifest.versionName)
        assertTrue(app.subscanner.android.core.AppUpdater.isNewerVersion(manifest.versionCode, 2))
        assertFalse(app.subscanner.android.core.AppUpdater.isNewerVersion(manifest.versionCode, 3))

        val arm64 = app.subscanner.android.core.AppUpdater.selectArtifact(manifest, arrayOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("arm64-v8a", arm64!!.first)
        assertEquals("abcdef", arm64.second.sha256)
        assertTrue(arm64.second.url.startsWith("https://github.com/ArminDevA/ArminNG/releases/download/"))
        assertEquals("https://github.com/ArminDevA/ArminNG/releases/tag/v1.0.2", manifest.releaseUrl)
        // Non-GitHub artifact URLs are rejected from the manifest
        assertNull(manifest.apks["armeabi-v7a"])

        assertTrue(app.subscanner.android.core.AppUpdater.isAllowedUpdateUrl("https://github.com/ArminDevA/ArminNG/releases/download/v1.1.9/a.apk"))
        assertTrue(app.subscanner.android.core.AppUpdater.isAllowedUpdateUrl("https://api.github.com/repos/ArminDevA/ArminNG/releases/latest"))
        assertTrue(app.subscanner.android.core.AppUpdater.isAllowedUpdateUrl("https://release-assets.githubusercontent.com/x"))
        assertFalse(app.subscanner.android.core.AppUpdater.isAllowedUpdateUrl("http://github.com/a.apk"))
        assertFalse(app.subscanner.android.core.AppUpdater.isAllowedUpdateUrl("https://evil.example.com/update.apk"))

        // GitHub Releases API parsing: manifest asset + fallback APK assets
        val releaseJson = """
            {
              "tag_name": "v1.1.9",
              "html_url": "https://github.com/ArminDevA/ArminNG/releases/tag/v1.1.9",
              "body": "notes",
              "assets": [
                {"name": "ArminNg-1.1.9-arm64-v8a-release.apk", "size": 19700000,
                 "browser_download_url": "https://github.com/ArminDevA/ArminNG/releases/download/v1.1.9/ArminNg-1.1.9-arm64-v8a-release.apk"},
                {"name": "ArminNg-1.1.9-armeabi-v7a-release.apk", "size": 20700000,
                 "browser_download_url": "https://github.com/ArminDevA/ArminNG/releases/download/v1.1.9/ArminNg-1.1.9-armeabi-v7a-release.apk"},
                {"name": "ArminNg-arm64-v8a-v31-to-v32.ssdelta", "size": 1420000,
                 "browser_download_url": "https://github.com/ArminDevA/ArminNG/releases/download/v1.1.9/ArminNg-arm64-v8a-v31-to-v32.ssdelta"},
                {"name": "version-release.json", "size": 3582,
                 "browser_download_url": "https://github.com/ArminDevA/ArminNG/releases/download/v1.1.9/version-release.json"},
                {"name": "evil.apk", "size": 1, "browser_download_url": "https://evil.example.com/evil.apk"}
              ]
            }
        """.trimIndent()
        val rel = app.subscanner.android.core.AppUpdater.parseGitHubRelease(releaseJson)
        assertNotNull(rel)
        assertEquals("1.1.9", rel!!.versionName)
        assertEquals(
            "https://github.com/ArminDevA/ArminNG/releases/download/v1.1.9/version-release.json",
            rel.manifestAssetUrl,
        )
        assertNotNull(rel.fallbackManifest)
        assertEquals(-1, rel.fallbackManifest!!.versionCode)
        assertEquals(2, rel.fallbackManifest.apks.size)
        assertEquals(19700000L, rel.fallbackManifest.apks["arm64-v8a"]!!.sizeBytes)

        // Releases LIST: the Windows release holding the Latest slot (and
        // drafts/prereleases) must never hide the newest Android release.
        val releasesListJson = """
            [
              {"tag_name": "windows-v1.0.0", "draft": false, "prerelease": false,
               "html_url": "https://github.com/ArminDevA/ArminNG/releases/tag/windows-v1.0.0",
               "body": "windows", "assets": [
                 {"name": "ArminNg-1.0.0-win-x64-portable.exe", "size": 90000000,
                  "browser_download_url": "https://github.com/ArminDevA/ArminNG/releases/download/windows-v1.0.0/ArminNg-1.0.0-win-x64-portable.exe"}
               ]},
              {"tag_name": "v9.9.9", "draft": true, "prerelease": false,
               "html_url": "https://github.com/ArminDevA/ArminNG/releases/tag/v9.9.9",
               "body": "draft", "assets": []},
              {"tag_name": "v1.4.0", "draft": false, "prerelease": true,
               "html_url": "https://github.com/ArminDevA/ArminNG/releases/tag/v1.4.0",
               "body": "beta", "assets": []},
              {"tag_name": "v1.3.2", "draft": false, "prerelease": false,
               "html_url": "https://github.com/ArminDevA/ArminNG/releases/tag/v1.3.2",
               "body": "android", "assets": [
                 {"name": "version-release.json", "size": 3434,
                  "browser_download_url": "https://github.com/ArminDevA/ArminNG/releases/download/v1.3.2/version-release.json"},
                 {"name": "ArminNg-1.3.2-arm64-v8a-release.apk", "size": 20000000,
                  "browser_download_url": "https://github.com/ArminDevA/ArminNG/releases/download/v1.3.2/ArminNg-1.3.2-arm64-v8a-release.apk"}
               ]},
              {"tag_name": "v1.3.1", "draft": false, "prerelease": false,
               "html_url": "https://github.com/ArminDevA/ArminNG/releases/tag/v1.3.1",
               "body": "older", "assets": []}
            ]
        """.trimIndent()
        val androidRel = app.subscanner.android.core.AppUpdater.parseLatestAndroidRelease(releasesListJson)
        assertNotNull(androidRel)
        assertEquals("v1.3.2", androidRel!!.tagName)
        assertEquals(
            "https://github.com/ArminDevA/ArminNG/releases/download/v1.3.2/version-release.json",
            androidRel.manifestAssetUrl,
        )
        assertNull(app.subscanner.android.core.AppUpdater.parseLatestAndroidRelease("[]"))
        assertNull(app.subscanner.android.core.AppUpdater.parseLatestAndroidRelease("{}"))

        // Version-name comparison for the fallback path
        assertTrue(app.subscanner.android.core.AppUpdater.compareVersionNames("1.1.9", "1.1.8") > 0)
        assertTrue(app.subscanner.android.core.AppUpdater.compareVersionNames("v1.2.0", "1.1.9") > 0)
        assertEquals(0, app.subscanner.android.core.AppUpdater.compareVersionNames("1.1.9", "1.1.9"))
        assertTrue(app.subscanner.android.core.AppUpdater.compareVersionNames("1.1.8", "1.1.9") < 0)
        assertNull(app.subscanner.android.core.AppUpdater.parseGitHubRelease("{}"))
    }

    @Test
    fun xrayV26EdgeCasesAndChunkedDecode() {
        val trojan = SubParser.parseConfig("trojan://secret@203.0.113.50:443?sni=tr.example.com&fp=notarealbrowser#TR")!!
        val tOut = XrayConfigBuilder.buildOutbound(trojan, "t_0")!!
        assertFalse(tOut.getJSONObject("settings").has("servers"))
        assertEquals("secret", tOut.getJSONObject("settings").getString("password"))
        assertEquals("chrome", tOut.getJSONObject("streamSettings").getJSONObject("tlsSettings").getString("fingerprint"))

        val legacyH2 = SubParser.parseConfig("vless://11111111-1111-1111-1111-111111111111@203.0.113.51:443?type=h2&security=tls#H2")!!
        assertNull(XrayConfigBuilder.buildOutbound(legacyH2, "h2_0"))

        val oddSid = SubParser.parseConfig(
            "vless://11111111-1111-1111-1111-111111111111@203.0.113.52:443?security=reality&sni=ex.com&pbk=AbCd&sid=abc#ODD"
        )!!
        assertNull(XrayConfigBuilder.buildOutbound(oddSid, "odd_0"))

        val chunked = "1a\r\n{\"ip\":\"1.2.3.4\",\"cc\":\"DE\"}\r\n0\r\n\r\n"
        val decoded = app.subscanner.android.core.GeoProbe.decodeChunkedIfNeeded("Transfer-Encoding: chunked", chunked)
        assertEquals("{\"ip\":\"1.2.3.4\",\"cc\":\"DE\"}", decoded)
    }

    @Test
    fun geoProbeRotationAndDeadlineHelpers() {
        val e0 = app.subscanner.android.core.GeoProbe.orderedEndpoints(0).map { it.host }
        val e1 = app.subscanner.android.core.GeoProbe.orderedEndpoints(1).map { it.host }
        val e2 = app.subscanner.android.core.GeoProbe.orderedEndpoints(2).map { it.host }
        assertEquals(listOf("ipwho.is", "ipinfo.io", "freeipapi.com"), e0)
        assertEquals(listOf("ipinfo.io", "freeipapi.com", "ipwho.is"), e1)
        assertEquals(listOf("freeipapi.com", "ipwho.is", "ipinfo.io"), e2)

        assertEquals(1500, app.subscanner.android.core.GeoProbe.remainingTimeoutMs(deadlineNs = 2_500_000_000L, nowNs = 1_000_000_000L))
        assertEquals(0, app.subscanner.android.core.GeoProbe.remainingTimeoutMs(deadlineNs = 1_000_000_000L, nowNs = 1_500_000_000L))
    }

    @Test
    fun defaultLinksSingleIranSubAndMigrationKeepsUserEdits() {
        assertEquals(
            "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/iran/configs_base64.txt",
            app.subscanner.android.core.DEFAULT_LINKS,
        )
        // Untouched old defaults migrate to the new single default.
        assertEquals(
            app.subscanner.android.core.DEFAULT_LINKS,
            app.subscanner.android.core.migrateDefaultLinks(app.subscanner.android.core.OLD_DEFAULT_LINKS),
        )
        // User-edited lists are never wiped.
        val mine = "https://example.com/my-sub.txt"
        assertEquals(mine, app.subscanner.android.core.migrateDefaultLinks(mine))
        val mixed = app.subscanner.android.core.OLD_DEFAULT_LINKS + "\n" + mine
        assertEquals(mixed, app.subscanner.android.core.migrateDefaultLinks(mixed))
    }

    @Test
    fun geoProbeWarmSampleBudgetAndMedianHelpers() {
        // At most two warm samples, excellent first sample exits early.
        assertEquals(2, app.subscanner.android.core.GeoProbe.MAX_WARM_SAMPLES)
        assertEquals(150, app.subscanner.android.core.GeoProbe.EXCELLENT_SAMPLE_MS)
        // Display = median of samples; ranking uses the best sample.
        assertEquals(300, app.subscanner.android.core.GeoProbe.medianPingMs(listOf(200, 400)))
        assertEquals(200, listOf(200, 400).minOrNull())
        assertEquals(250, app.subscanner.android.core.GeoProbe.medianPingMs(listOf(250)))
        assertEquals(null, app.subscanner.android.core.GeoProbe.medianPingMs(emptyList()))
    }

    @Test
    fun deltaPatcherReconstructsExactTargetAndMatchesManifest() {
        val dir = createTempDirectory("ssdelta_test").toFile()
        try {
            val baseBytes = ByteArray(16 * 1024) { i -> ((i * 31) and 0xFF).toByte() }
            val targetBytes = baseBytes.copyOf()
            // Mutate a small middle slice (simulating updated classes.dex)
            for (i in 4096 until 4608) {
                targetBytes[i] = ((i * 17 + 9) and 0xFF).toByte()
            }
            val baseFile = File(dir, "base.apk").apply { writeBytes(baseBytes) }
            val targetFile = File(dir, "target.apk").apply { writeBytes(targetBytes) }
            val patchFile = File(dir, "update.ssdelta")
            val outFile = File(dir, "rebuilt.apk")

            val baseSha = app.subscanner.android.core.DeltaPatcher.sha256Hex(baseFile)
            val targetSha = app.subscanner.android.core.DeltaPatcher.sha256Hex(targetFile)

            fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) {
                hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
            }

            java.io.DataOutputStream(patchFile.outputStream()).use { raw ->
                raw.write("SSDLT1\n".toByteArray(Charsets.US_ASCII))
                raw.writeInt(5)
                raw.writeInt(6)
                raw.write(hexToBytes(baseSha))
                raw.write(hexToBytes(targetSha))
                raw.writeLong(targetBytes.size.toLong())
                java.io.DataOutputStream(java.util.zip.GZIPOutputStream(raw)).use { ops ->
                    // COPY [0..4096)
                    ops.writeByte(0x01)
                    ops.writeLong(0L)
                    ops.writeInt(4096)
                    // ADD [4096..4608)
                    ops.writeByte(0x02)
                    ops.writeInt(512)
                    ops.write(targetBytes, 4096, 512)
                    // COPY [4608..16384)
                    ops.writeByte(0x01)
                    ops.writeLong(4608L)
                    ops.writeInt(targetBytes.size - 4608)
                    // END
                    ops.writeByte(0x00)
                }
            }

            val hdr = app.subscanner.android.core.DeltaPatcher.applyPatch(
                baseFile = baseFile,
                patchFile = patchFile,
                outputFile = outFile,
                expectedBaseSha256 = baseSha,
                expectedTargetSha256 = targetSha,
            )
            assertEquals(5, hdr.baseVersionCode)
            assertEquals(6, hdr.targetVersionCode)
            assertEquals(targetSha, app.subscanner.android.core.DeltaPatcher.sha256Hex(outFile))

            val manifestJson = """
                {
                  "versionCode": 6,
                  "versionName": "1.0.5",
                  "apks": {
                    "arm64-v8a": {
                      "url": "https://github.com/ArminDevA/ArminNG/releases/download/v1.0.5/a.apk",
                      "sha256": "$targetSha",
                      "sizeBytes": ${targetBytes.size},
                      "deltas": [
                        {
                          "fromVersionCode": 5,
                          "baseSha256": "$baseSha",
                          "url": "https://github.com/ArminDevA/ArminNG/releases/download/v1.0.5/d.ssdelta",
                          "sha256": "${app.subscanner.android.core.DeltaPatcher.sha256Hex(patchFile)}",
                          "sizeBytes": ${patchFile.length()}
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()
            val m = app.subscanner.android.core.AppUpdater.parseManifest(manifestJson)!!
            val art = m.apks["arm64-v8a"]!!
            // Delta without baseSignerSha256 is rejected (audit hardening: signer must match).
            assertNull(app.subscanner.android.core.AppUpdater.selectMatchingDelta(art, 5, baseSha))
            assertNull(app.subscanner.android.core.AppUpdater.selectMatchingDelta(art, 4, baseSha))
            assertNull(app.subscanner.android.core.AppUpdater.selectMatchingDelta(art, 5, "0".repeat(64)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun githubRecursiveParsingAndVpnConfigTests() {
        val treeRef = SubFetcher.parseGitHubRepoRef("https://github.com/owner/repo/tree/main/sub/configs?tab=readme-ov-file")
        assertNotNull(treeRef)
        assertEquals("owner", treeRef!!.owner)
        assertEquals("repo", treeRef.repo)
        assertEquals("main", treeRef.branch)
        assertEquals("sub/configs", treeRef.subPath)

        val gitRef = SubFetcher.parseGitHubRepoRef("https://github.com/foo/bar.git/")
        assertNotNull(gitRef)
        assertEquals("bar", gitRef!!.repo)
        assertNull(gitRef.branch)

        val repoEntries = listOf(
            "README.md" to "https://raw/README.md",
            "scripts/check.py" to "https://raw/check.py",
            "sub/all_sub" to "https://raw/sub/all_sub",
            "sub/all_sub_base64" to "https://raw/sub/all_sub_base64",
        )
        assertEquals(listOf("https://raw/sub/all_sub"), SubFetcher.selectRepoTxtUrls(repoEntries))

        val md = """
            Check this config: `vless://11111111-1111-1111-1111-111111111111@203.0.113.10:443?security=tls&sni=ex.com#MD`
            - [sub link](https://raw.githubusercontent.com/user/repo/main/sub/mix.txt)
            ![logo](https://raw.githubusercontent.com/user/repo/main/logo.png)
        """.trimIndent()
        val inline = SubParser.extractConfigLines(md)
        assertEquals(1, inline.size)
        assertTrue(inline.first().startsWith("vless://"))
        val urls = SubParser.extractSubUrlsFromMarkdown(md)
        assertEquals(listOf("https://raw.githubusercontent.com/user/repo/main/sub/mix.txt"), urls)

        val d = SubParser.parseConfig("trojan://secret@203.0.113.60:443?sni=tr.example.com#TR")!!
        val vpnJson = XrayConfigBuilder.buildVpnConfig(d, mtu = 1500)
        assertNotNull(vpnJson)
        val parsed = JSONObject(vpnJson!!)
        assertTrue(parsed.has("stats"))
        assertTrue(parsed.getJSONObject("policy").getJSONObject("system").getBoolean("statsOutboundDownlink"))
        assertEquals("tun", parsed.getJSONArray("inbounds").getJSONObject(0).getString("protocol"))
        assertEquals("proxy", parsed.getJSONArray("outbounds").getJSONObject(0).getString("tag"))

        val (tx, rx) = XrayConfigBuilder.parseTrafficStats("proxy,uplink,1200;proxy,downlink,4800;direct,downlink,50;")
        assertEquals(1200L, tx)
        assertEquals(4800L, rx)
    }

    @Test
    fun vpnRoutingModesAndDnsPresets() {
        val d = SubParser.parseConfig("trojan://secret@203.0.113.60:443?sni=tr.example.com#TR")!!

        val globalJson = XrayConfigBuilder.buildVpnConfig(
            details = d,
            mtu = 1480,
            routingMode = app.subscanner.android.core.RoutingMode.GLOBAL,
            dnsPreset = app.subscanner.android.core.DnsPreset.QUAD9,
        )!!
        val globalObj = JSONObject(globalJson)
        assertEquals("AsIs", globalObj.getJSONObject("routing").getString("domainStrategy"))
        val globalRules = globalObj.getJSONObject("routing").getJSONArray("rules")
        assertEquals(5, globalRules.length()) // 1.2.7: dns-internal + dns + quic-block + v6-direct + proxy (no LAN bypass)
        assertEquals(
            "https://9.9.9.9/dns-query",
            globalObj.getJSONObject("dns").getJSONArray("servers").getString(0),
        )
        // 1.2.7: DoH only, no plain-IP fallback
        assertEquals(1, globalObj.getJSONObject("dns").getJSONArray("servers").length())

        val iranJson = XrayConfigBuilder.buildVpnConfig(
            details = d,
            mtu = 1500,
            routingMode = app.subscanner.android.core.RoutingMode.BYPASS_IRAN,
            dnsPreset = app.subscanner.android.core.DnsPreset.ADGUARD,
        )!!
        val iranObj = JSONObject(iranJson)
        assertEquals("IPIfNonMatch", iranObj.getJSONObject("routing").getString("domainStrategy"))
        val iranRules = iranObj.getJSONObject("routing").getJSONArray("rules")
        assertEquals(7, iranRules.length()) // 1.2.7: dns-internal + dns + quic-block + v6-direct + lan + .ir + proxy
        val irRule = iranRules.getJSONObject(5)
        assertEquals("direct", irRule.getString("outboundTag"))
        assertEquals("regexp:\\.ir$", irRule.getJSONArray("domain").getString(0))
        assertEquals(
            "https://94.140.14.14/dns-query",
            iranObj.getJSONObject("dns").getJSONArray("servers").getString(0),
        )
    }

    @Test
    fun vpnSlipNetPowerOptionsTest() {
        val tlsNode = SubParser.parseConfig("trojan://secret@203.0.113.60:443?sni=tr.example.com#TR")!!
        val json = XrayConfigBuilder.buildVpnConfig(
            details = tlsNode,
            mtu = 900, // clamped to 1280
            routingMode = app.subscanner.android.core.RoutingMode.BYPASS_LAN,
            dnsPreset = app.subscanner.android.core.DnsPreset.CLOUDFLARE,
            customDohUrl = "https://dns.example.org/dns-query",
            bypassDomains = "https://Example.COM/path, sub.test.ir ; invalid domain",
            blockQuic = true,
            tlsFragment = true,
            enableLocalProxy = true,
        )!!
        val root = JSONObject(json)

        // MTU clamp
        assertEquals(1280, root.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings").getInt("mtu"))

        // Local SOCKS5 + HTTP proxy inbounds
        val inbounds = root.getJSONArray("inbounds")
        assertEquals(3, inbounds.length())
        assertEquals("socks-in", inbounds.getJSONObject(1).getString("tag"))
        assertEquals(10808, inbounds.getJSONObject(1).getInt("port"))
        assertEquals("http-in", inbounds.getJSONObject(2).getString("tag"))
        assertEquals(10809, inbounds.getJSONObject(2).getInt("port"))

        // Custom DoH prepended ahead of preset
        val dnsServers = root.getJSONObject("dns").getJSONArray("servers")
        assertEquals("https://dns.example.org/dns-query", dnsServers.getString(0))
        assertEquals("https://1.1.1.1/dns-query", dnsServers.getString(1))

        // TLS Fragment freedom outbound + sockopt.dialerProxy
        val proxyOut = root.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("fragment", proxyOut.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
        val outbounds = root.getJSONArray("outbounds")
        var foundFragment = false
        for (i in 0 until outbounds.length()) {
            val o = outbounds.getJSONObject(i)
            if (o.getString("tag") == "fragment") {
                foundFragment = true
                assertEquals("tlshello", o.getJSONObject("settings").getJSONObject("fragment").getString("packets"))
            }
        }
        assertTrue(foundFragment)

        // Bypass domains parsed cleanly + IPIfNonMatch strategy
        assertEquals(listOf("example.com", "sub.test.ir"), XrayConfigBuilder.parseBypassDomains("https://Example.COM/path, sub.test.ir ; invalid domain"))
        val routing = root.getJSONObject("routing")
        assertEquals("IPIfNonMatch", routing.getString("domainStrategy"))

        // Block QUIC rule + bypass domain rule present
        val rules = routing.getJSONArray("rules")
        var hasQuicBlock = false
        var hasCustomBypass = false
        for (i in 0 until rules.length()) {
            val r = rules.getJSONObject(i)
            if (r.optString("outboundTag") == "block" && r.optString("network") == "udp" && r.optString("port") == "443") {
                hasQuicBlock = true
            }
            if (r.optString("outboundTag") == "direct" && r.has("domain")) {
                val doms = r.getJSONArray("domain")
                if (doms.length() == 2 && doms.getString(0) == "domain:example.com" && doms.getString(1) == "domain:sub.test.ir") {
                    hasCustomBypass = true
                }
            }
        }
        assertTrue(hasQuicBlock)
        assertTrue(hasCustomBypass)

        // Hysteria2 skips TLS fragment dialerProxy
        val hyNode = SubParser.parseConfig("hy2://pw@203.0.113.9:443?sni=hy.example.com#HY2")!!
        val hyJson = XrayConfigBuilder.buildVpnConfig(hyNode, tlsFragment = true)!!
        val hyProxy = JSONObject(hyJson).getJSONArray("outbounds").getJSONObject(0)
        assertFalse(hyProxy.getJSONObject("streamSettings").has("sockopt"))

        // Invalid custom DoH ignored gracefully
        val badDohJson = XrayConfigBuilder.buildVpnConfig(tlsNode, customDohUrl = "http://not-https.local/dns")!!
        assertEquals(
            "https://1.1.1.1/dns-query",
            JSONObject(badDohJson).getJSONObject("dns").getJSONArray("servers").getString(0),
        )
    }

    @Test
    fun firefoxBridgeConfigAndParserTest() {
        val bridgeJson = XrayConfigBuilder.buildSocksBridgeVpnConfig(
            socksHost = "127.0.0.1",
            socksPort = 10810,
            mtu = 1400,
            routingMode = app.subscanner.android.core.RoutingMode.BYPASS_IRAN,
            dnsPreset = app.subscanner.android.core.DnsPreset.CLOUDFLARE,
            blockQuic = true,
        )
        val obj = JSONObject(bridgeJson)
        assertEquals(1400, obj.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings").getInt("mtu"))
        val proxyOut = obj.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("proxy", proxyOut.getString("tag"))
        assertEquals("socks", proxyOut.getString("protocol"))
        assertEquals("127.0.0.1", proxyOut.getJSONObject("settings").getString("address"))
        assertEquals(10810, proxyOut.getJSONObject("settings").getInt("port"))
        assertTrue(proxyOut.getJSONObject("settings").getBoolean("udp"))

        assertEquals(
            "127.0.0.1" to 10810,
            app.subscanner.android.firefox.FirefoxCoreManager.parseHostPort("127.0.0.1:10810"),
        )
        assertEquals(
            "127.0.0.1" to 10820,
            app.subscanner.android.firefox.FirefoxCoreManager.parseHostPort("0.0.0.0:10820"),
        )
        assertNull(app.subscanner.android.firefox.FirefoxCoreManager.parseHostPort("bad-addr"))
        assertTrue(
            app.subscanner.android.firefox.FirefoxCoreManager.loginUrl("test@example.com")
                .startsWith("https://accounts.firefox.com/?context=fx_desktop_v3&service=sync&action=email&email="),
        )
    }

    @Test
    fun firefoxWebChannelReplyPreservesTypesAndNormalizesToken() {
        val fx = app.subscanner.android.firefox.FirefoxCoreManager
        assertEquals("null", fx.toJsonLiteral(null))
        assertEquals("null", fx.toJsonLiteral(org.json.JSONObject.NULL))
        assertEquals("42", fx.toJsonLiteral(42))
        assertEquals("true", fx.toJsonLiteral(true))
        assertEquals("\"abc\"", fx.toJsonLiteral("abc"))

        val replyInt = fx.buildWebChannelReplyJs("status", 7, "fxaccounts:fxa_status", "{\"ok\":true}")
        assertTrue(replyInt.contains("(\"status\", 7, \"fxaccounts:fxa_status\", {\"ok\":true})"))

        val replyNull = fx.buildWebChannelReplyJs("status", org.json.JSONObject.NULL, "fxaccounts:can_link_account", "{\"ok\":true}")
        assertTrue(replyNull.contains("(\"status\", null, \"fxaccounts:can_link_account\", {\"ok\":true})"))

        val upperToken = "A".repeat(64)
        assertEquals("a".repeat(64), fx.normalizeSessionToken("  $upperToken \n"))
        assertTrue(fx.isValidSessionToken(upperToken))
        assertFalse(fx.isValidSessionToken("xyz"))

        assertEquals("me@mozilla.org", fx.normalizeBrowserEmail("me@mozilla.org", "other@mozilla.org"))
        assertEquals("fallback@mozilla.org", fx.normalizeBrowserEmail("  ", " fallback@mozilla.org "))

        val hook = fx.buildWebChannelHookJs()
        assertTrue(hook.contains("addEventListener('WebChannelMessageToChrome', onChannel, true)"))
    }

    @Test
    fun bilingualCountryMatcherHandlesPersianAndAliases() {
        val m = app.subscanner.android.core.CountryMatcher
        assertTrue(m.matches("آمریکا", "US", "United States"))
        assertTrue(m.matches("امریکا", "US", "United States"))
        assertTrue(m.matches("ايالات متحده", "US", "United States"))
        assertTrue(m.matches("usa", "US", "United States"))
        assertTrue(m.matches("آلمان", "DE", "Germany"))
        assertTrue(m.matches("المان", "DE", "Germany"))
        assertTrue(m.matches("هلند", "NL", "Netherlands"))
        assertTrue(m.matches("england", "GB", "United Kingdom"))
        assertTrue(m.matches("انگلیس", "GB", "United Kingdom"))
        assertTrue(m.matches("ترکیه", "TR", "Turkey"))
        assertTrue(m.matches("دبی", "AE", "United Arab Emirates"))
        assertFalse(m.matches("آمریکا", "DE", "Germany"))
        assertFalse(m.matches("ژاپن", "US", "United States"))
    }

    @Test
    fun multiConfigClipboardExtractionHandlesSameLineMultilineAndBase64() {
        val c1 = "vless://11111111-1111-1111-1111-111111111111@203.0.113.10:443?security=tls&sni=a.example.com#NodeOne"
        val c2 = "trojan://secretpass@203.0.113.11:443?sni=b.example.com#NodeTwo"
        val c3 = "hy2://pw@203.0.113.12:443?sni=c.example.com#NodeThree"

        // Same line separated by spaces
        val sameLine = "$c1 $c2   $c3"
        val extractedSame = SubParser.extractConfigLines(sameLine)
        assertEquals(3, extractedSame.size)
        assertEquals(c1, extractedSame[0])
        assertEquals(c2, extractedSame[1])
        assertEquals(c3, extractedSame[2])

        // Multiline with noise and duplicates (extractConfigLines deduplicates via LinkedHashSet)
        val multi = "Here are configs:\n$c1\n$c2\n\n$c1\n$c3"
        val extractedMulti = SubParser.extractConfigLines(multi)
        assertEquals(3, extractedMulti.size)
        assertEquals(3, SubParser.deduplicate(extractedMulti, skipPrivateHosts = true).size)

        // Base64 bundle
        val b64 = Base64.getEncoder().encodeToString("$c1\n$c2".toByteArray(Charsets.UTF_8))
        val extractedB64 = SubParser.extractConfigLines(b64)
        assertEquals(2, extractedB64.size)

        // Single link with spaces in remark stays intact
        val spacedRemark = "vless://11111111-1111-1111-1111-111111111111@203.0.113.15:443?security=tls#US Fast Node 01"
        val singleOut = SubParser.extractConfigLines(spacedRemark)
        assertEquals(1, singleOut.size)
        assertEquals(spacedRemark, singleOut[0])
    }

    @Test
    fun lastScanSnapshotSavesAndRestoresRoundTrip() {
        val dir = createTempDirectory("last_scan_test").toFile()
        try {
            val file = File(dir, "last_scan_results.json")
            val rawDe = "trojan://pw@203.0.113.40:443?sni=de.example.com#DE1"
            val rawUs = "vless://11111111-1111-1111-1111-111111111111@203.0.113.41:443?security=tls&sni=us.example.com#US1"
            val dDe = SubParser.parseConfig(rawDe)!!
            val dUs = SubParser.parseConfig(rawUs)!!
            val groups = ResultsExporter.groupByExitIp(
                listOf(
                    VerifiedNode(rawDe, dDe, 88, "198.51.100.10", "Germany", "DE"),
                    VerifiedNode(rawUs, dUs, 145, "198.51.100.20", "United States", "US"),
                ),
            )
            val snap = ResultsExporter.LastScanSnapshot(
                countries = groups,
                lastUpdatedAt = "2026-12-27 10:00:00",
                totalParsed = 1234,
                tcpReachable = 210,
            )
            ResultsExporter.saveLastScan(file, snap)
            assertTrue(file.exists())

            val loaded = ResultsExporter.loadLastScan(file)
            assertNotNull(loaded)
            assertEquals("2026-12-27 10:00:00", loaded!!.lastUpdatedAt)
            assertEquals(1234, loaded.totalParsed)
            assertEquals(210, loaded.tcpReachable)
            assertEquals(2, loaded.countries.size)

            val de = loaded.countries.first { it.code == "DE" }
            assertEquals(88, de.bestPingMs)
            assertEquals("198.51.100.10", de.items.first().exitIp)
            assertEquals(rawDe, de.items.first().rawConfig)

            val us = loaded.countries.first { it.code == "US" }
            assertEquals(145, us.bestPingMs)
            assertEquals("198.51.100.20", us.items.first().exitIp)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun privateSubHeaderParsingAndQuotaCalculations() {
        val ui = app.subscanner.android.core.parseSubscriptionUserInfo(
            "upload=1073741824; download=2147483648; total=10737418240; expire=2000000000",
        )
        assertNotNull(ui)
        assertEquals(1073741824L, ui!!.uploadBytes)
        assertEquals(2147483648L, ui.downloadBytes)
        assertEquals(10737418240L, ui.totalBytes)
        assertEquals(2000000000L, ui.expireEpochSec)

        val titleB64 = "base64:" + Base64.getEncoder().encodeToString("VIP Panel".toByteArray(Charsets.UTF_8))
        assertEquals("VIP Panel", app.subscanner.android.core.parseProfileTitle(titleB64))
        assertEquals("Direct Name", app.subscanner.android.core.parseProfileTitle("Direct Name"))

        val sub = app.subscanner.android.core.PrivateSub(
            id = "s1",
            name = "VIP",
            url = "https://panel.example.com/sub/abc",
            uploadBytes = ui.uploadBytes,
            downloadBytes = ui.downloadBytes,
            totalBytes = ui.totalBytes,
            expireEpochSec = 1000L + 5 * 86400L,
        )
        assertEquals(3221225472L, sub.usedBytes)
        assertEquals(7516192768L, sub.remainingBytes)
        assertEquals(0.3f, sub.usageFraction, 0.01f)
        assertEquals(5, sub.daysLeft(nowEpochSec = 1000L))
        assertFalse(sub.isExpired(nowEpochSec = 1000L))
        assertTrue(sub.isExpired(nowEpochSec = 1000L + 6 * 86400L))
    }

    @Test
    fun encryptedBackupRoundTripErrorsAndSanitizedLogs() {
        val bm = app.subscanner.android.core.BackupManager
        val orig = app.subscanner.android.core.BackupManager.BackupPayload(
            linksText = "https://example.com/sub.txt",
            privateSubs = listOf(
                app.subscanner.android.core.PrivateSub(
                    id = "p1",
                    name = "HomeVIP",
                    url = "https://vip.example.com/secret?token=abc",
                    uploadBytes = 100L,
                    downloadBytes = 200L,
                    totalBytes = 1000L,
                    expireEpochSec = 1900000000L,
                    configCount = 12,
                ),
            ),
            pinnedNodes = listOf(
                app.subscanner.android.core.PinnedNode(
                    id = "k1",
                    rawConfig = "vless://11111111-1111-1111-1111-111111111111@203.0.113.10:443#DE",
                    remark = "DE",
                    protocol = "vless",
                    net = "tcp",
                    country = "Germany",
                    countryCode = "DE",
                    exitIp = "198.51.100.1",
                    lastPingMs = 95,
                    pinnedAt = "12:00:00",
                ),
            ),
            settings = app.subscanner.android.core.ScanSettings(
                concurrency = 120,
                accentPreset = app.subscanner.android.core.AccentPreset.VIOLET,
                splitTunnelPackages = setOf("org.telegram.messenger"),
            ),
        )

        val encrypted = bm.exportEncrypted(orig, "StrongPass!42", 22, "1.0.21", iterations = 20_000)
        assertFalse(encrypted.contains("11111111-1111-1111-1111-111111111111"))
        assertFalse(encrypted.contains("vip.example.com"))

        val restored = bm.importEncrypted(encrypted, "StrongPass!42")
        assertEquals(orig.linksText, restored.linksText)
        assertEquals(1, restored.privateSubs.size)
        assertEquals("HomeVIP", restored.privateSubs.first().name)
        assertEquals(1, restored.pinnedNodes.size)
        assertEquals(app.subscanner.android.core.AccentPreset.VIOLET, restored.settings.accentPreset)
        assertEquals(setOf("org.telegram.messenger"), restored.settings.splitTunnelPackages)

        // Wrong passphrase -> WRONG_PASSPHRASE
        val wrongErr = runCatching { bm.importEncrypted(encrypted, "WrongPass") }.exceptionOrNull()
        assertTrue(wrongErr is app.subscanner.android.core.BackupManager.BackupException)
        assertEquals(
            app.subscanner.android.core.BackupManager.BackupError.WRONG_PASSPHRASE,
            (wrongErr as app.subscanner.android.core.BackupManager.BackupException).error,
        )

        // Corrupt JSON -> CORRUPT_FILE
        val corruptErr = runCatching { bm.importEncrypted("{not json", "StrongPass!42") }.exceptionOrNull()
        assertEquals(
            app.subscanner.android.core.BackupManager.BackupError.CORRUPT_FILE,
            (corruptErr as app.subscanner.android.core.BackupManager.BackupException).error,
        )

        // Newer formatVersion -> UNSUPPORTED_NEW_VERSION
        val newerJson = JSONObject(encrypted).put("formatVersion", 99).toString()
        val newerErr = runCatching { bm.importEncrypted(newerJson, "StrongPass!42") }.exceptionOrNull()
        assertEquals(
            app.subscanner.android.core.BackupManager.BackupError.UNSUPPORTED_NEW_VERSION,
            (newerErr as app.subscanner.android.core.BackupManager.BackupException).error,
        )

        // Sanitized logs must strip configs, UUIDs, tokens, emails, and IPs
        val rawLog = "Error vless://11111111-1111-1111-1111-111111111111@203.0.113.5:443#N user=me@example.com token=secret123 ip=198.51.100.9"
        val clean = bm.sanitizeLogMessage(rawLog)
        assertFalse(clean.contains("vless://"))
        assertFalse(clean.contains("203.0.113.5"))
        assertFalse(clean.contains("198.51.100.9"))
        assertFalse(clean.contains("me@example.com"))
        assertFalse(clean.contains("secret123"))
    }

    @Test
    fun ed25519ManifestVerificationAndSameSignerDeltaGuard() {
        val pubHex = "1740776a80969aaaee97c47d5854df68d100b65d4344fa81a8d22b3d73192e2c"
        val payB64 = "eyJ2ZXJzaW9uQ29kZSI6MjQsInZlcnNpb25OYW1lIjoiMS4xLjEiLCJzaWduZXJTaGEyNTYiOiI3YTljZDk5YzliZTM2ZTkyNjdlYzg3OWViMjk2ZTQ2OTExMGY2OGI2OTVlZWEzZWY2MjNkMWVhZTZhZTY0MzE3IiwicmVsZWFzZVVybCI6Imh0dHBzOi8vZ2l0aHViLmNvbS9Bcm1pbjEzODkxMjE5QS9Bcm1pbk5HL3JlbGVhc2VzL3RhZy92MS4xLjEiLCJhcGtzIjp7ImFybTY0LXY4YSI6eyJ1cmwiOiJodHRwczovL2dpdGh1Yi5jb20vQXJtaW4xMzg5MTIxOUEvQXJtaW5ORy9yZWxlYXNlcy9kb3dubG9hZC92MS4xLjEvYS5hcGsiLCJzaGEyNTYiOiJhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhIiwic2l6ZUJ5dGVzIjoxMDAwfX19"
        val sigB64 = "1psfU/dqQDdGnAz1voYAGDaaSb4+EWUnG1paJh8AycTjRl8IF29kUDDfotlaQ8txznP8tURx5im8f2Bg26D8Ag=="

        val validEnv = JSONObject()
            .put("format", "subscanner-signed-manifest")
            .put("payloadB64", payB64)
            .put("signatureEd25519", sigB64)
            .toString()

        val parsed = app.subscanner.android.core.AppUpdater.parseAndVerifySignedManifest(validEnv, pubHex)
        assertNotNull(parsed)
        assertEquals(24, parsed!!.versionCode)
        assertEquals("1.1.1", parsed.versionName)

        // Wrong public key (production key vs test key) must reject
        assertNull(app.subscanner.android.core.AppUpdater.parseAndVerifySignedManifest(validEnv))

        // Tampered payload must reject
        val badPay = Base64.getEncoder().encodeToString(
            String(Base64.getDecoder().decode(payB64)).replace("1.1.1", "9.9.9").toByteArray(),
        )
        val tamperedEnv = JSONObject()
            .put("format", "subscanner-signed-manifest")
            .put("payloadB64", badPay)
            .put("signatureEd25519", sigB64)
            .toString()
        assertNull(app.subscanner.android.core.AppUpdater.parseAndVerifySignedManifest(tamperedEnv, pubHex))

        // Tampered signature must reject
        val badSig = sigB64.replaceRange(0, 1, if (sigB64[0] == 'J') "K" else "J")
        val badSigEnv = JSONObject()
            .put("format", "subscanner-signed-manifest")
            .put("payloadB64", payB64)
            .put("signatureEd25519", badSig)
            .toString()
        assertNull(app.subscanner.android.core.AppUpdater.parseAndVerifySignedManifest(badSigEnv, pubHex))

        // Cross-signer delta (debug -> release) must be rejected
        val art = app.subscanner.android.core.ApkArtifact(
            url = "https://github.com/ArminDevA/ArminNG/releases/download/v1.0.5/a.apk",
            sha256 = "b".repeat(64),
            sizeBytes = 30_000_000L,
            deltas = listOf(
                app.subscanner.android.core.DeltaArtifact(
                    fromVersionCode = 22,
                    baseSha256 = "c".repeat(64),
                    baseSignerSha256 = "7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317",
                    url = "https://github.com/ArminDevA/ArminNG/releases/download/v1.0.5/d.ssdelta",
                    sha256 = "d".repeat(64),
                    sizeBytes = 800_000L,
                ),
            ),
        )
        assertNull(
            app.subscanner.android.core.AppUpdater.selectMatchingDelta(
                artifact = art,
                installedVersionCode = 22,
                installedBaseSha256 = "c".repeat(64),
                installedSignerSha256 = "ef534405301ef08fb4df5fbd555bb8dcbc42bf4f1f469979a63defcad782c812",
                manifestSignerSha256 = "7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317",
            ),
        )
        assertNotNull(
            app.subscanner.android.core.AppUpdater.selectMatchingDelta(
                artifact = art,
                installedVersionCode = 22,
                installedBaseSha256 = "c".repeat(64),
                installedSignerSha256 = "7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317",
                manifestSignerSha256 = "7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317",
            ),
        )
    }

    @Test
    fun privateSubRobustParsingFormatsAndClipboardUrls() {
        val sampleNode = "vless://11111111-1111-1111-1111-111111111111@203.0.113.10:443?encryption=none&security=tls&sni=example.com&type=ws&path=%2Fws#DE-VIP"
        val b64 = Base64.getEncoder().encodeToString(sampleNode.toByteArray(Charsets.UTF_8))

        // 1. Base64 with BOM, spaces, zero-width char, and missing padding
        val dirtyB64 = "\uFEFF  ${b64.trimEnd('=')} \u200B\r\n"
        assertEquals(listOf(sampleNode), SubParser.extractConfigLines(dirtyB64))

        // 2. Comment-prefixed Base64 (e.g. X-UI / Marzban / Cloudflare Worker)
        val commented = """
            #profile-title: base64:${Base64.getEncoder().encodeToString("MyVIP".toByteArray(Charsets.UTF_8))}
            #subscription-userinfo: upload=1024; download=2048; total=10737418240; expire=1900000000
            $b64
        """.trimIndent()
        assertEquals(listOf(sampleNode), SubParser.extractConfigLines(commented))
        assertEquals("MyVIP", app.subscanner.android.core.parseProfileTitleFromBody(commented))
        val ui = app.subscanner.android.core.parseUserInfoFromBody(commented)
        assertNotNull(ui)
        assertEquals(1024L, ui!!.uploadBytes)
        assertEquals(2048L, ui.downloadBytes)
        assertEquals(10737418240L, ui.totalBytes)

        // 3. Double-base64 encoded subscription
        val doubleB64 = Base64.getEncoder().encodeToString(b64.toByteArray(Charsets.UTF_8))
        assertEquals(listOf(sampleNode), SubParser.extractConfigLines(doubleB64))

        // 4. URL-encoded share link
        val urlEncoded = java.net.URLEncoder.encode(sampleNode, "UTF-8")
        assertEquals(listOf(sampleNode), SubParser.extractConfigLines(urlEncoded))

        // 5. Sing-box JSON subscription
        val singboxJson = """
            {
              "outbounds": [
                {
                  "type": "vless",
                  "tag": "SB-DE",
                  "server": "203.0.113.55",
                  "server_port": 443,
                  "uuid": "22222222-2222-2222-2222-222222222222",
                  "tls": { "enabled": true, "server_name": "sb.example.com" },
                  "transport": { "type": "ws", "path": "/s", "headers": { "Host": "sb.example.com" } }
                }
              ]
            }
        """.trimIndent()
        val sbOut = SubParser.extractConfigLines(singboxJson)
        assertEquals(1, sbOut.size)
        val sbParsed = SubParser.parseConfig(sbOut.first())
        assertNotNull(sbParsed)
        assertEquals("203.0.113.55", sbParsed!!.host)
        assertEquals("ws", sbParsed.net)

        // 6. Clash YAML flow map + block map
        val clashYaml = """
            proxies:
              - {name: CL-1, type: trojan, server: 203.0.113.70, port: 443, password: pw1, tls: true, sni: cl.example.com}
              - name: CL-2
                type: ss
                server: 203.0.113.71
                port: 8388
                cipher: aes-256-gcm
                password: secret
        """.trimIndent()
        val yamlOut = SubParser.extractConfigLines(clashYaml)
        assertEquals(2, yamlOut.size)
        assertNotNull(SubParser.parseConfig(yamlOut[0]))
        assertNotNull(SubParser.parseConfig(yamlOut[1]))

        // 7. Clipboard subscription URL detection
        val urls = SubParser.extractSubscriptionUrls("https://panel.example.com/sub/abc#MySub\nhttps://sub2.example.com/list")
        assertEquals(
            listOf("https://panel.example.com/sub/abc#MySub", "https://sub2.example.com/list"),
            urls,
        )

        // 8. Backup round-trip preserves cachedConfigs
        val sub = app.subscanner.android.core.PrivateSub(
            id = "sub-1",
            name = "VIP",
            url = "https://panel.example.com/sub/abc",
            totalBytes = 10_000_000_000L,
            configCount = 1,
            cachedConfigs = listOf(sampleNode),
        )
        val payload = app.subscanner.android.core.BackupManager.BackupPayload(
            linksText = "",
            privateSubs = listOf(sub),
            pinnedNodes = emptyList(),
            settings = app.subscanner.android.core.ScanSettings(),
        )
        val enc = app.subscanner.android.core.BackupManager.exportEncrypted(payload, "pw1234", 24, "1.1.1", iterations = 10_000)
        val dec = app.subscanner.android.core.BackupManager.importEncrypted(enc, "pw1234")
        assertEquals(listOf(sampleNode), dec.privateSubs.first().cachedConfigs)
    }

    @Test
    fun firefoxUrlEncodingAndPingBodyBuilder() {
        assertEquals(
            "user%40example.com",
            app.subscanner.android.firefox.FirefoxCoreManager.encodePathSegment(" user@example.com "),
        )
        assertEquals(
            "id%2Fwith%20space",
            app.subscanner.android.firefox.FirefoxCoreManager.encodePathSegment("id/with space"),
        )
        // RFC 3986 path segment: URLEncoder left "*" raw and encoded "~".
        assertEquals(
            "a%2Ab%21c~d",
            app.subscanner.android.firefox.FirefoxCoreManager.encodePathSegment("a*b!c~d"),
        )
        assertEquals(
            "127.0.0.1:10820",
            app.subscanner.android.firefox.FirefoxCoreManager.normalizeDashboardAddr("http://127.0.0.1:10820/"),
        )
        assertNull(app.subscanner.android.firefox.FirefoxCoreManager.normalizeDashboardAddr("no-port"))
        val body = app.subscanner.android.firefox.FirefoxCoreManager.buildPingLocationsBody(
            listOf("de", " nl ", "", "us"),
            fresh = true,
        )
        val obj = JSONObject(body)
        assertTrue(obj.getBoolean("fresh"))
        assertFalse(obj.getBoolean("stream"))
        val codes = obj.getJSONArray("codes")
        assertEquals(3, codes.length())
        assertEquals("de", codes.getString(0))
        assertEquals("nl", codes.getString(1))
        assertEquals("us", codes.getString(2))
    }

    @Test
    fun firefoxAccountParsingAndActionReconciliation() {
        val fx = app.subscanner.android.firefox.FirefoxCoreManager
        val payload = JSONObject(
            """
            {"accounts":[
              {"id":"acc/1","email":"a@example.com","label":"A","enabled":true,
               "is_active":true,"status":"ready",
               "usage":{"limit_bytes":1000,"remaining_bytes":250,"checked_at":"2026-12-27T00:00:00Z"}},
              {"account_id":"acc2","email":"b@example.com","name":"B","active":false,
               "status":"reauth_required","reason_code":"signin_required"}
            ]}
            """.trimIndent(),
        )
        val accounts = fx.parseAccounts(payload)
        assertEquals(2, accounts.size)
        assertEquals("acc/1", accounts[0].id)
        assertEquals("A", accounts[0].name)
        assertTrue(accounts[0].active)
        assertEquals(75.0, accounts[0].usedPercent, 0.001)
        assertEquals("2026-12-27T00:00:00Z", accounts[0].usageCheckedAt)
        assertEquals("acc2", accounts[1].id)
        assertEquals("signin_required", accounts[1].reasonCode)

        // A stale list right after the core accepts an action must not be
        // treated as proof; the optimistic state is what the user sees
        // while the manager re-reads until the core confirms.
        assertFalse(fx.accountActionConfirmed(accounts, "acc/1", "remove"))
        val afterRemove = fx.applyOptimisticAccountAction(accounts, "acc/1", "remove")
        assertEquals(listOf("acc2"), afterRemove.map { it.id })
        assertTrue(fx.accountActionConfirmed(afterRemove, "acc/1", "remove"))

        assertFalse(fx.accountActionConfirmed(accounts, "acc2", "activate"))
        val afterActivate = fx.applyOptimisticAccountAction(accounts, "acc2", "activate")
        assertTrue(fx.accountActionConfirmed(afterActivate, "acc2", "activate"))
        assertFalse(afterActivate.first { it.id == "acc/1" }.active)
        assertTrue(fx.accountActionConfirmed(accounts, "acc2", "refresh"))
        assertFalse(fx.accountActionConfirmed(accounts, "missing", "refresh"))

        // HTTP 200 with an error field is not a successful account action.
        var threw = false
        try {
            fx.throwIfApiError(JSONObject().put("error", "unknown account"))
        } catch (e: IllegalStateException) {
            threw = e.message == "unknown account"
        }
        assertTrue(threw)
        fx.throwIfApiError(JSONObject().put("ok", true))
    }

    @Test
    fun subAndTxtConfigsMergeIntoCountryListsWithSourceTags() {
        fun node(host: String, ping: Int, cc: String, country: String) = VerifiedNode(
            rawConfig = "vless://u@$host:443#x",
            details = NodeDetails(protocol = "vless", host = host, port = 443, uuid = "u-$host"),
            pingMs = ping,
            exitIp = host,
            country = country,
            countryCode = cc,
        )
        val scanDe = node("scan.example", 120, "DE", "Germany")
        val subDe = node("sub.example", 80, "DE", "Germany")
        val subNl = node("sub2.example", 60, "NL", "Netherlands")
        val txtDe = node("txt.example", 200, "DE", "Germany")
        val dupOfScan = node("scan.example", 90, "DE", "Germany")
        val state = ScanUiState(
            countries = listOf(app.subscanner.android.core.CountryGroup("DE", "Germany", listOf(scanDe))),
            privateSubs = listOf(PrivateSub(id = "s1", name = "MySub", url = "https://x/sub")),
            importedFiles = listOf(
                ImportedTextSource("f1", "mine.txt", "/tmp/mine.txt", 1, "", listOf(txtDe.rawConfig)),
            ),
            privateSubNodeResults = mapOf(
                "s1" to mapOf(
                    subDe.details.dedupKey() to subDe,
                    subNl.details.dedupKey() to subNl,
                    dupOfScan.details.dedupKey() to dupOfScan,
                ),
                "f1" to mapOf(txtDe.details.dedupKey() to txtDe),
            ),
        )
        val merged = state.mergedCountries()
        // NL (best 60) before DE (best 80); DE holds scan+sub+txt, deduped.
        assertEquals(listOf("NL", "DE"), merged.map { it.code })
        assertEquals(listOf(80, 120, 200), merged[1].items.map { it.pingMs })
        val tags = state.sourceTagsByNodeKey()
        assertEquals("MySub", tags[subDe.details.dedupKey()])
        assertEquals("MySub", tags[scanDe.details.dedupKey()])
        assertEquals("mine.txt", tags[txtDe.details.dedupKey()])
        // txt source carries its configs like a sub.
        assertEquals(listOf(txtDe.rawConfig), state.importedFiles[0].cachedConfigs)
    }

    @Test
    fun scanLinksMigrateToRenamableSubsAndTagsFollowCustomName() {
        val existing = listOf(PrivateSub(id = "s0", name = "Mine", url = "https://x.example/sub"))
        val links = listOf(
            app.subscanner.android.core.DEFAULT_LINKS,
            "https://x.example/sub", // already a sub: skipped
            "https://github.com/owner/repo",
            "https://y.example/list.txt#My%20List",
            "not-a-url",
            app.subscanner.android.core.DEFAULT_LINKS, // duplicate: skipped
        ).joinToString("\n")
        val migrated = app.subscanner.android.core.migrateScanLinksToSubs(links, existing)
        assertEquals(3, migrated.size)
        assertEquals("0xRadikal · ایران", migrated[0].name)
        assertEquals("owner/repo", migrated[1].name)
        assertEquals("My List", migrated[2].name)
        assertTrue(migrated.all { it.nameCustomized })

        // Renamed txt/pasted sub: tag shows the custom name, not the file.
        val node = VerifiedNode(
            rawConfig = "vless://u@h.example:443#x",
            details = NodeDetails(protocol = "vless", host = "h.example", port = 443, uuid = "u"),
            pingMs = 50, exitIp = "h.example", country = "Germany", countryCode = "DE",
        )
        val state = ScanUiState(
            importedFiles = listOf(
                ImportedTextSource(
                    "f1", "mine.txt", "/tmp/mine.txt", 1, "", listOf(node.rawConfig),
                    customName = "اسم دلخواه", origin = "paste",
                ),
            ),
            privateSubNodeResults = mapOf("f1" to mapOf(node.details.dedupKey() to node)),
        )
        assertEquals("اسم دلخواه", state.importedFiles[0].displayName)
        assertEquals("اسم دلخواه", state.sourceTagsByNodeKey()[node.details.dedupKey()])
    }

    @Test
    fun connectProbeWaitsForFirstRealSuccess() = runBlocking {
        var attempts = 0
        var clock = 0L
        val ready = ConnectProbe.awaitReady(
            timeoutMs = 20_000L,
            retryDelayMs = 1L,
            nowMs = { clock },
        ) {
            attempts++
            clock += 3_000L
            if (attempts < 3) -1L else 123L
        }
        assertEquals(123L, ready)
        assertEquals(3, attempts)
    }

    @Test
    fun connectProbeTimesOutHonestly() = runBlocking {
        var clock = 0L
        val ready = ConnectProbe.awaitReady(
            timeoutMs = 5_000L,
            retryDelayMs = 1L,
            nowMs = { clock },
        ) {
            clock += 3_000L
            -1L
        }
        assertNull(ready)
    }

    @Test
    fun connectProbeStopsWhenCancelled() = runBlocking {
        var cancelled = false
        val ready = ConnectProbe.awaitReady(
            timeoutMs = 60_000L,
            retryDelayMs = 1L,
            isCancelled = { cancelled },
        ) {
            cancelled = true
            -1L
        }
        assertNull(ready)
    }
}
