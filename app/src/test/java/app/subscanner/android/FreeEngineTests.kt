package app.subscanner.android

import app.subscanner.android.core.FreeEngineMode
import app.subscanner.android.core.FreeEngines
import app.subscanner.android.core.TorTransport
import app.subscanner.android.core.VpnEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Free WARP / Psiphon / Tor engines: command lines, bridge logic, moat parsing. */
class FreeEngineTests {

    private val obfs4 =
        "obfs4 192.0.2.1:443 0123456789ABCDEF0123456789ABCDEF01234567 " +
            "cert=abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789ab iat-mode=0"
    private val webtunnel =
        "webtunnel 192.0.2.2:443 0123456789ABCDEF0123456789ABCDEF01234567 " +
            "url=https://example.com/abc ver=0.0.1"
    private val snowflake =
        "snowflake 192.0.2.3:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 " +
            "fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 " +
            "url=https://snowflake-broker.torproject.net/ fronts=cdn.example.com ice=stun:stun.example.com:3478"

    @Test
    fun engineMappingAndPlaceholders() {
        assertEquals(FreeEngineMode.WARP, FreeEngineMode.fromEngine(VpnEngine.WARP))
        assertEquals(FreeEngineMode.PSIPHON, FreeEngineMode.fromEngine(VpnEngine.PSIPHON))
        assertEquals(FreeEngineMode.TOR, FreeEngineMode.fromEngine(VpnEngine.TOR))
        assertNull(FreeEngineMode.fromEngine(VpnEngine.XRAY))
        assertTrue(FreeEngines.isPlaceholder("warp"))
        assertTrue(FreeEngines.isPlaceholder("firefox"))
        assertFalse(FreeEngines.isPlaceholder("vless"))
        // Distinct SOCKS ports per engine, none colliding with Firefox.
        val ports = FreeEngineMode.entries.map { it.socksPort }
        assertEquals(ports.size, ports.toSet().size)
    }

    @Test
    fun warpCommandNeedsNoConfig() {
        val args = FreeEngines.commandArgs(FreeEngineMode.WARP)
        // Turbo scan + lifted startup deadline: balanced scan alone
        // measured ~39s on a fast network, past the old 60s app cap.
        assertEquals(
            listOf("--masque", "--turbo", "--startup-secs", "150", "--bind", "127.0.0.1:18190"),
            args,
        )
        val env = FreeEngines.environment(FreeEngineMode.WARP, "/data/aether-warp")
        assertEquals("masque", env["AETHER_PROTOCOL"])
        // Android has no writable /tmp for the engine/helpers.
        assertEquals("/data/aether-warp/tmp", env["TMPDIR"])
    }

    @Test
    fun psiphonCommandAndRegionValidation() {
        assertEquals(
            listOf("--psiphon-only", "--bind", "127.0.0.1:18191"),
            FreeEngines.commandArgs(FreeEngineMode.PSIPHON),
        )
        assertEquals(
            listOf(
                "--psiphon-only", "--psiphon-bin", "/lib/libpsiphon.so",
                "--bind", "127.0.0.1:18191",
            ),
            FreeEngines.commandArgs(FreeEngineMode.PSIPHON, psiphonBinPath = "/lib/libpsiphon.so"),
        )
        assertEquals(
            listOf("--psiphon-only", "--bind", "127.0.0.1:18191", "--psiphon-region", "DE"),
            FreeEngines.commandArgs(FreeEngineMode.PSIPHON, psiphonRegion = "de"),
        )
        // Junk regions never reach the command line.
        assertFalse(
            FreeEngines.commandArgs(FreeEngineMode.PSIPHON, psiphonRegion = "DE;rm -rf")
                .contains("--psiphon-region"),
        )
        val env = FreeEngines.environment(
            FreeEngineMode.PSIPHON,
            "/data/aether-psiphon",
            psiphonBinPath = "/lib/libpsiphon.so",
        )
        assertEquals("only", env["AETHER_PSIPHON"])
        assertEquals("/lib/libpsiphon.so", env["AETHER_PSIPHON_BIN"])
    }

    @Test
    fun torCommandWithAndWithoutBridgeFile() {
        assertEquals(
            listOf("--tor-only", "--bind", "127.0.0.1:18192"),
            FreeEngines.commandArgs(FreeEngineMode.TOR),
        )
        assertEquals(
            listOf("--tor-only", "--bind", "127.0.0.1:18192", "--tor-bridge-file", "/data/b.txt"),
            FreeEngines.commandArgs(FreeEngineMode.TOR, bridgeFilePath = "/data/b.txt"),
        )
        // Helper path explicit + built-in bridges immediately when no
        // fetched/manual bridge file exists (no 75s direct-first wait).
        assertEquals(
            listOf(
                "--tor-only",
                "--tor-pt", "obfs4=/lib/liblyrebird.so",
                "--tor-pt", "webtunnel=/lib/liblyrebird.so",
                "--tor-pt", "snowflake=/lib/liblyrebird.so",
                "--tor-bridges",
                "--bind", "127.0.0.1:18192",
            ),
            FreeEngines.commandArgs(
                FreeEngineMode.TOR,
                lyrebirdBinPath = "/lib/liblyrebird.so",
                torBridgesImmediately = true,
            ),
        )
        val env = FreeEngines.environment(
            FreeEngineMode.TOR,
            "/data/aether-tor",
            lyrebirdBinPath = "/lib/liblyrebird.so",
        )
        assertEquals("only", env["AETHER_TOR"])
        assertTrue(env["AETHER_TOR_PT"]!!.contains("obfs4=/lib/liblyrebird.so"))
        assertTrue(env["AETHER_TOR_PT"]!!.contains("snowflake=/lib/liblyrebird.so"))
        assertEquals(
            "obfs4=/lib/liblyrebird.so;webtunnel=/lib/liblyrebird.so;snowflake=/lib/liblyrebird.so",
            env["AETHER_TOR_PT"],
        )
    }

    @Test
    fun bridgeLineValidation() {
        assertTrue(FreeEngines.isValidBridgeLine(obfs4))
        assertTrue(FreeEngines.isValidBridgeLine(webtunnel))
        assertTrue(FreeEngines.isValidBridgeLine(snowflake))
        assertTrue(FreeEngines.isValidBridgeLine("Bridge $obfs4"))
        assertFalse(FreeEngines.isValidBridgeLine(""))
        assertFalse(FreeEngines.isValidBridgeLine("obfs4 192.0.2.1:443")) // no cert/iat
        assertFalse(FreeEngines.isValidBridgeLine("webtunnel 192.0.2.2:443")) // no url
        assertFalse(FreeEngines.isValidBridgeLine("snowflake 192.0.2.3:80")) // no fingerprint
        assertFalse(FreeEngines.isValidBridgeLine("obfs4 not-an-address cert=x iat-mode=0"))
        assertFalse(FreeEngines.isValidBridgeLine("$obfs4\nmalicious"))
        assertEquals("obfs4", FreeEngines.bridgeTransport(obfs4))
        assertEquals("snowflake", FreeEngines.bridgeTransport(snowflake))
        assertNull(FreeEngines.bridgeTransport("192.0.2.9:9001"))
    }

    @Test
    fun parseAndSelectBridges() {
        val parsed = FreeEngines.parseBridgeLines(
            "$obfs4\n\nBridge $webtunnel\ngarbage line\n$obfs4\n$snowflake",
        )
        assertEquals(3, parsed.size)
        // AUTO prefers snowflake, then webtunnel, then obfs4.
        val auto = FreeEngines.selectBridges(parsed, TorTransport.AUTO)
        assertEquals(listOf(snowflake, webtunnel, obfs4), auto)
        assertEquals(listOf(obfs4), FreeEngines.selectBridges(parsed, TorTransport.OBFS4))
        assertEquals(listOf(snowflake), FreeEngines.selectBridges(parsed, TorTransport.SNOWFLAKE))
        assertTrue(FreeEngines.selectBridges(parsed, TorTransport.DIRECT).isEmpty())
        assertEquals(2, FreeEngines.selectBridges(parsed, TorTransport.AUTO, max = 2).size)
    }

    @Test
    fun moatBuiltinParsing() {
        val json = """
            {"data":[{"bridges":{
              "obfs4":["$obfs4","broken"],
              "snowflake":["$snowflake"],
              "webtunnel":["$webtunnel"]
            }}]}
        """.trimIndent()
        val lines = FreeEngines.parseMoatBuiltin(json)
        assertEquals(setOf(obfs4, snowflake, webtunnel), lines.toSet())
        assertTrue(FreeEngines.parseMoatBuiltin("not json").isEmpty())
        assertTrue(FreeEngines.parseMoatBuiltin("{}").isEmpty())
    }

    @Test
    fun moatSettingsParsing() {
        val json = """
            {"settings":[{"bridges":{"type":"obfs4","bridge_strings":["$obfs4"]}},
                          {"bridges":{"type":"snowflake","bridge_strings":["$snowflake","junk"]}}]}
        """.trimIndent()
        val lines = FreeEngines.parseMoatSettings(json)
        assertEquals(setOf(obfs4, snowflake), lines.toSet())
        assertTrue(FreeEngines.parseMoatSettings("[]").isEmpty())
    }

    @Test
    fun bridgeFileContentIsTorrcShaped() {
        val content = FreeEngines.bridgeFileContent(listOf(obfs4, "junk", snowflake, obfs4))
        assertEquals("Bridge $obfs4\nBridge $snowflake\n", content)
        assertEquals("", FreeEngines.bridgeFileContent(emptyList()))
    }

    @Test
    fun readyTimeoutsCoverMeasuredStartup() {
        // WARP scan budget is 120s inside the binary; the app cap must
        // exceed it or first connect can never succeed when filtered.
        assertTrue(FreeEngines.readyTimeoutMs(FreeEngineMode.WARP) >= 180_000L)
        assertTrue(FreeEngines.readyTimeoutMs(FreeEngineMode.PSIPHON) >= 240_000L)
        assertTrue(FreeEngines.readyTimeoutMs(FreeEngineMode.TOR) >= 300_000L)
    }

    @Test
    fun cleanLogLineStripsAnsi() {
        assertEquals(
            "INFO tor: bootstrapping",
            FreeEngines.cleanLogLine("\u001B[32m INFO\u001B[0m tor: bootstrapping  "),
        )
        assertEquals("", FreeEngines.cleanLogLine("   "))
    }

    @Test
    fun readyTimeoutsGrowWithEngineSlowness() {
        assertTrue(
            FreeEngines.readyTimeoutMs(FreeEngineMode.WARP) <
                FreeEngines.readyTimeoutMs(FreeEngineMode.PSIPHON),
        )
        assertTrue(
            FreeEngines.readyTimeoutMs(FreeEngineMode.PSIPHON) <
                FreeEngines.readyTimeoutMs(FreeEngineMode.TOR),
        )
    }
}
