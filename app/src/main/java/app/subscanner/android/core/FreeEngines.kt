package app.subscanner.android.core

import org.json.JSONObject

/**
 * Free, no-config engines (WARP / Psiphon / Tor) driven through the
 * Aether binary that already ships in the app as `libaether.so`
 * (official release binary, AGPL-3.0; no Aether code is copied here —
 * this file only builds its documented command line / environment).
 *
 * Aether exposes a local SOCKS5 proxy for every mode, so the VPN
 * service bridges it into the existing Xray TUN exactly like the
 * Firefox engine: engine process -> 127.0.0.1 SOCKS -> Xray -> TUN.
 */
enum class FreeEngineMode(val protocol: String, val socksPort: Int) {
    WARP("warp", 18190),
    PSIPHON("psiphon", 18191),
    TOR("tor", 18192),
    ;

    companion object {
        fun fromProtocol(protocol: String): FreeEngineMode? =
            entries.firstOrNull { it.protocol == protocol }

        fun fromEngine(engine: VpnEngine): FreeEngineMode? = when (engine) {
            VpnEngine.WARP -> WARP
            VpnEngine.PSIPHON -> PSIPHON
            VpnEngine.TOR -> TOR
            else -> null
        }
    }
}

object FreeEngines {

    const val SOCKS_HOST = "127.0.0.1"

    /** Protocols that are placeholder nodes, not scanned Xray configs. */
    val PLACEHOLDER_PROTOCOLS = setOf("firefox", "warp", "psiphon", "tor")

    fun isPlaceholder(protocol: String): Boolean = protocol in PLACEHOLDER_PROTOCOLS

    /**
     * How long the through-tunnel probe may take before the connect is
     * declared failed. Tor bootstrap through bridges and Psiphon tunnel
     * setup are far slower than a scanned Xray node.
     */
    // Measured against the official binary (Linux build, same version):
    // WARP balanced scan alone took ~39s on a fast network and its scan
    // budget is 120s, so the old 60s cap killed it before it could ever
    // connect on a filtered network. Tor direct-first wastes 75s before
    // bridges. These budgets cover registration/scan/bootstrap honestly.
    fun readyTimeoutMs(mode: FreeEngineMode): Long = when (mode) {
        FreeEngineMode.WARP -> 180_000L
        FreeEngineMode.PSIPHON -> 240_000L
        FreeEngineMode.TOR -> 300_000L
    }

    /** Strips ANSI colour codes / control chars from an engine log line. */
    fun cleanLogLine(line: String): String =
        line.replace(Regex("\u001B\\[[0-9;]*m"), "")
            .filter { it.code >= 0x20 }
            .trim()
            .take(200)

    /**
     * Aether command line for [mode]. Flags (not prompts) select
     * everything, so the process never waits on stdin:
     *  - WARP: plain MASQUE WARP, identity auto-registered on first run
     *    into the working directory — no config from the user.
     *  - Psiphon: `--psiphon-only`, credentials/server list built into
     *    the official binary; optional exit [psiphonRegion].
     *  - Tor: `--tor-only`; bridges come from [bridgeFilePath] when
     *    auto-fetch/manual lines produced one, otherwise Aether's own
     *    automatic bridge discovery stays in charge.
     */
    fun commandArgs(
        mode: FreeEngineMode,
        bridgeFilePath: String? = null,
        psiphonRegion: String = "",
        psiphonBinPath: String? = null,
        lyrebirdBinPath: String? = null,
        torBridgesImmediately: Boolean = false,
    ): List<String> {
        val bind = "$SOCKS_HOST:${mode.socksPort}"
        return when (mode) {
            // --turbo stops at the first answering gateway (fresh-state
            // measured ~6s vs ~41s balanced); --startup-secs lifts the
            // binary's own 30s MASQUE deadline, which a filtered
            // network's scan cannot meet.
            FreeEngineMode.WARP -> listOf(
                "--masque", "--turbo", "--startup-secs", "150", "--bind", bind,
            )
            FreeEngineMode.PSIPHON -> buildList {
                add("--psiphon-only")
                if (!psiphonBinPath.isNullOrBlank()) {
                    add("--psiphon-bin")
                    add(psiphonBinPath)
                }
                add("--bind")
                add(bind)
                val region = psiphonRegion.trim().uppercase()
                if (region.matches(Regex("[A-Z]{2}"))) {
                    add("--psiphon-region")
                    add(region)
                }
            }
            FreeEngineMode.TOR -> buildList {
                add("--tor-only")
                if (!lyrebirdBinPath.isNullOrBlank()) {
                    // Explicit flags as well as AETHER_TOR_PT env: the
                    // helper lives in nativeLibraryDir, not beside the
                    // binary or in ./pt where Aether would look itself.
                    for (transport in listOf("obfs4", "webtunnel", "snowflake")) {
                        add("--tor-pt")
                        add("$transport=$lyrebirdBinPath")
                    }
                }
                if (torBridgesImmediately) {
                    // No fetched/manual bridges: use Aether's built-in
                    // bridge discovery at once instead of burning the
                    // 75s direct-first wait on a filtered network.
                    add("--tor-bridges")
                }
                add("--bind")
                add(bind)
                if (!bridgeFilePath.isNullOrBlank()) {
                    add("--tor-bridge-file")
                    add(bridgeFilePath)
                }
            }
        }
    }

    /**
     * Environment for the Aether process. Helper binaries (Psiphon
     * console client, lyrebird pluggable transports) ship beside
     * Aether in the official archive under `pt/`; on Android they are
     * packaged as `libpsiphon.so` / `liblyrebird.so` in the native
     * library dir and pointed to explicitly, because the process
     * working directory is app-private storage.
     */
    fun environment(
        mode: FreeEngineMode,
        homeDir: String,
        psiphonBinPath: String? = null,
        lyrebirdBinPath: String? = null,
    ): Map<String, String> = buildMap {
        put("HOME", homeDir)
        // Android has no writable /tmp; Go/Rust helpers (psiphon,
        // lyrebird, arti) that need a temp dir must land in app storage.
        put("TMPDIR", "$homeDir/tmp")
        when (mode) {
            FreeEngineMode.WARP -> put("AETHER_PROTOCOL", "masque")
            FreeEngineMode.PSIPHON -> {
                put("AETHER_PSIPHON", "only")
                if (!psiphonBinPath.isNullOrBlank()) {
                    put("AETHER_PSIPHON_BIN", psiphonBinPath)
                }
            }
            FreeEngineMode.TOR -> {
                put("AETHER_TOR", "only")
                if (!lyrebirdBinPath.isNullOrBlank()) {
                    // AETHER_TOR_PT takes protocol=path pairs separated by ";"
                    // (per the binary's own --help; commas do not parse).
                    put(
                        "AETHER_TOR_PT",
                        "obfs4=$lyrebirdBinPath;webtunnel=$lyrebirdBinPath;snowflake=$lyrebirdBinPath",
                    )
                }
            }
        }
    }

    // ---- Tor bridge lines -------------------------------------------------

    private val TRANSPORTS = setOf("obfs4", "webtunnel", "snowflake", "meek_lite", "vanilla")

    /** Transport named by a bridge line, or null for a plain relay line. */
    fun bridgeTransport(line: String): String? {
        val first = line.trim().removePrefix("Bridge ").trim()
            .split(Regex("\\s+")).firstOrNull()?.lowercase() ?: return null
        return first.takeIf { it in TRANSPORTS && it != "vanilla" }
    }

    /**
     * A bridge line is usable when it carries an address (host:port or
     * a snowflake rendezvous) and, for obfs4/webtunnel, the parameters
     * the transport cannot start without. Lines are never trusted
     * blindly: they end up in a file the Tor client parses.
     */
    fun isValidBridgeLine(line: String): Boolean {
        val trimmed = line.trim().removePrefix("Bridge ").trim()
        if (trimmed.isEmpty() || trimmed.length > 1024) return false
        if (trimmed.any { it == '\n' || it == '\r' || it.code < 0x20 }) return false
        val parts = trimmed.split(Regex("\\s+"))
        val transport = bridgeTransport(trimmed)
        return when (transport) {
            "snowflake" -> parts.size >= 2 && trimmed.contains("fingerprint=")
            "obfs4" -> parts.size >= 4 &&
                isHostPort(parts[1]) &&
                trimmed.contains("cert=") &&
                trimmed.contains("iat-mode=")
            "webtunnel" -> parts.size >= 3 &&
                isHostPort(parts[1]) &&
                trimmed.contains("url=")
            null -> parts.isNotEmpty() && isHostPort(parts[0])
            else -> false
        }
    }

    private fun isHostPort(value: String): Boolean {
        val host = value.substringBeforeLast(':', "")
        val port = value.substringAfterLast(':', "").toIntOrNull() ?: return false
        if (host.isBlank() || port !in 1..65535) return false
        return host.all { it.isLetterOrDigit() || it in ".-_[]:" }
    }

    /** Valid, de-duplicated bridge lines from arbitrary text (paste/file). */
    fun parseBridgeLines(text: String): List<String> =
        text.lineSequence()
            .map { it.trim().removePrefix("Bridge ").trim() }
            .filter { isValidBridgeLine(it) }
            .distinct()
            .toList()

    /**
     * Picks the lines for the chosen transport. AUTO keeps a mix with
     * snowflake first (no bridge address needed, hardest to block by
     * address), then webtunnel, then obfs4 — the same preference order
     * Tor Browser's connection assist effectively tries.
     */
    fun selectBridges(lines: List<String>, transport: TorTransport, max: Int = 12): List<String> {
        val valid = lines.filter { isValidBridgeLine(it) }.distinct()
        val picked = when (transport) {
            TorTransport.AUTO -> {
                val order = listOf("snowflake", "webtunnel", "obfs4")
                order.flatMap { t -> valid.filter { bridgeTransport(it) == t } } +
                    valid.filter { bridgeTransport(it) == null }
            }
            TorTransport.DIRECT -> emptyList()
            TorTransport.OBFS4 -> valid.filter { bridgeTransport(it) == "obfs4" }
            TorTransport.WEBTUNNEL -> valid.filter { bridgeTransport(it) == "webtunnel" }
            TorTransport.SNOWFLAKE -> valid.filter { bridgeTransport(it) == "snowflake" }
        }
        return picked.take(max)
    }

    /**
     * Parses the Tor Project moat circumvention `builtin` response:
     * `{ "data": [ { "bridges": { "obfs4": [...], "snowflake": [...] } } ] }`
     * (shape has varied slightly across versions, so every string that
     * looks like a bridge line under a transport key is collected).
     */
    fun parseMoatBuiltin(json: String): List<String> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = node.opt(key)
                        if (key.lowercase() in TRANSPORTS && value is org.json.JSONArray) {
                            for (i in 0 until value.length()) {
                                value.optString(i).takeIf { it.isNotBlank() }?.let(out::add)
                            }
                        } else {
                            walk(value)
                        }
                    }
                }
                is org.json.JSONArray -> for (i in 0 until node.length()) walk(node.opt(i))
            }
        }
        walk(root)
        return out.filter { isValidBridgeLine(it) }.distinct()
    }

    /**
     * Parses moat circumvention `settings` responses, where each
     * suggested setting carries `bridges: { transport, bridge_strings }`.
     */
    fun parseMoatSettings(json: String): List<String> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    val strings = node.optJSONArray("bridge_strings")
                    if (strings != null) {
                        for (i in 0 until strings.length()) {
                            strings.optString(i).takeIf { it.isNotBlank() }?.let(out::add)
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) walk(node.opt(keys.next()))
                }
                is org.json.JSONArray -> for (i in 0 until node.length()) walk(node.opt(i))
            }
        }
        walk(root)
        return out.filter { isValidBridgeLine(it) }.distinct()
    }

    /** Bridge-file content in torrc shape, one `Bridge <line>` per row. */
    fun bridgeFileContent(lines: List<String>): String =
        lines.filter { isValidBridgeLine(it) }
            .distinct()
            .joinToString("\n") { "Bridge $it" }
            .let { if (it.isEmpty()) "" else it + "\n" }
}
