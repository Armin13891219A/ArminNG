package app.subscanner.android.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Which engine can run which node protocol.
 *
 * Xray and mihomo overlap on the classic five; TUIC / AnyTLS / WireGuard /
 * AmneziaWG / SSR / Mieru / SOCKS5 / HTTP only run on mihomo. A mihomo-only
 * node must never be handed to Xray (it would fail or, worse, be silently
 * skipped by the scanner), and must connect via mihomo even when the
 * selected engine is Xray.
 */
object EngineSupport {
    val XRAY_PROTOCOLS = setOf("vless", "vmess", "trojan", "shadowsocks", "hysteria2")
    val MIHOMO_ONLY_PROTOCOLS = setOf(
        "tuic", "anytls", "wireguard", "amneziawg", "ssr", "mieru", "socks5", "http",
    )
    val MIHOMO_PROTOCOLS = XRAY_PROTOCOLS + MIHOMO_ONLY_PROTOCOLS

    /** UDP-native protocols: no TCP pre-check, no TCP delay measurement. */
    val UDP_PROTOCOLS = setOf("hysteria2", "tuic", "wireguard", "amneziawg")

    fun isMihomoOnly(details: NodeDetails): Boolean =
        details.protocol.lowercase() in MIHOMO_ONLY_PROTOCOLS

    fun isUdpNative(details: NodeDetails): Boolean =
        details.protocol.lowercase() in UDP_PROTOCOLS ||
            (details.protocol.lowercase() == "mieru" &&
                details.extras["transport"]?.equals("UDP", ignoreCase = true) == true)

    fun supports(engine: VpnEngine, details: NodeDetails): Boolean = when (engine) {
        VpnEngine.XRAY -> details.protocol.lowercase() in XRAY_PROTOCOLS &&
            XrayConfigBuilder.buildOutbound(details, "chk", allowInsecure = false) != null
        VpnEngine.MIHOMO -> MihomoConfigBuilder.buildProxy(details, "chk") != null
        VpnEngine.FIREFOX -> details.protocol == "firefox"
    }

    /** Engine that will actually run [details] given the user's selection. */
    fun effectiveEngine(selected: VpnEngine, details: NodeDetails): VpnEngine = when {
        details.protocol == "firefox" -> VpnEngine.FIREFOX
        isMihomoOnly(details) -> VpnEngine.MIHOMO
        selected == VpnEngine.MIHOMO -> VpnEngine.MIHOMO
        else -> VpnEngine.XRAY
    }
}

/**
 * Builds mihomo (MetaCubeX) configs from [NodeDetails].
 *
 * The config is JSON — mihomo's YAML parser accepts JSON — but it must be
 * serialized by [toYamlSafeJson], NOT [JSONObject.toString]: org.json
 * escapes the sequence `</` as `<\/` (an XSS guard), and `\/` is not a
 * valid YAML escape, so any node field containing `</` (path, host, SNI,
 * password, DoH URL, ...) made the core die at startup with
 * "Parse config error: yaml: found unknown escape character" (1.3.8
 * device failure). Shape mirrors how the scanner and the VPN bridge
 * use the core:
 *  - one `proxies` entry per node,
 *  - one loopback SOCKS `listeners` entry per node, pinned to that proxy
 *    (`proxy:` field), so probing/bridging never depends on group state,
 *  - `mode: global`, no TUN (Xray owns the TUN; see SubScannerVpnService),
 *  - no geoip/geosite rules, so no .dat files are needed.
 */
object MihomoConfigBuilder {

    /** Pinned upstream core; bump deliberately, with the fetch script. */
    const val CORE_VERSION = "v1.19.36"

    private val VALID_FINGERPRINTS = setOf(
        "chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq",
        "random", "randomized",
    )

    /**
     * A malformed REALITY key/short-id makes mihomo reject the WHOLE
     * config at startup ("invalid REALITY public key"), killing every
     * other node in a scanner batch. Refuse such nodes here instead;
     * the scanner filters null proxies and the VPN path reports the
     * node as unsupported rather than dying silently.
     */
    private fun realityShapeUsable(d: NodeDetails): Boolean =
        d.pbk.isBlank() ||
            (SubParser.isValidRealityKey(d.pbk) && SubParser.isValidShortId(d.sid))

    fun buildConfig(
        entries: List<Pair<Int, NodeDetails>>,
        dnsPreset: DnsPreset = DnsPreset.CLOUDFLARE,
        customDohUrl: String = "",
    ): String? {
        if (entries.isEmpty()) return null
        val proxies = JSONArray()
        val listeners = JSONArray()
        entries.forEachIndexed { idx, (port, details) ->
            val name = "node-$idx"
            val proxy = buildProxy(details, name) ?: return null
            proxies.put(proxy)
            listeners.put(
                JSONObject()
                    .put("name", "socks-$idx")
                    .put("type", "socks")
                    .put("listen", "127.0.0.1")
                    .put("port", port)
                    .put("udp", true)
                    .put("proxy", name),
            )
        }
        val doh = customDohUrl.trim().ifBlank { dnsPreset.dohUrl }
        val root = JSONObject()
            .put("mode", "global")
            .put("log-level", "warning")
            .put("ipv6", true)
            .put("allow-lan", false)
            .put("bind-address", "127.0.0.1")
            // Dial every resolved IP concurrently (node hostnames on
            // Iranian networks often resolve to a dead/filtered first
            // address; sequential dialing stalls connect for seconds).
            .put("tcp-concurrent", true)
            // No process rules exist in this config; matching only
            // costs per-connection work on Android.
            .put("find-process-mode", "off")
            .put("unified-delay", true)
            .put(
                "profile",
                JSONObject().put("store-selected", false).put("store-fake-ip", false),
            )
            .put("proxies", proxies)
            .put("listeners", listeners)
            .put(
                "dns",
                JSONObject()
                    .put("enable", true)
                    // Xray side already forces UseIPv4 for app DNS;
                    // AAAA answers here only add happy-eyeballs stalls
                    // on IPv6-broken mobile networks. Top-level ipv6
                    // stays on so literal IPv6 destinations still dial.
                    .put("ipv6", false)
                    .put("enhanced-mode", "normal")
                    // Plain IP first: DoH to 1.1.1.1/8.8.8.8 is often
                    // filtered direct from Iran, and a nameserver that
                    // must time out before fallback slows every lookup
                    // (incl. the node hostname at connect time).
                    .put("nameserver", JSONArray().put(dnsPreset.ip).put(doh))
                    .put("default-nameserver", JSONArray().put(dnsPreset.ip).put("8.8.8.8")),
            )
        return toYamlSafeJson(root)
    }

    /**
     * Serializes [value] (JSONObject / JSONArray / String / Number /
     * Boolean / null) as JSON that is also valid YAML — mihomo parses the
     * config file with a YAML parser, so every string escape emitted here
     * must exist in YAML's double-quoted scalar escape set. In particular
     * `/` is never escaped (org.json's `<\/` broke the core; see class
     * doc), and control / line-break characters use `\uXXXX`, which both
     * JSON and YAML accept.
     */
    internal fun toYamlSafeJson(value: Any?): String {
        val sb = StringBuilder()
        writeJsonValue(sb, value)
        return sb.toString()
    }

    private fun writeJsonValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null, JSONObject.NULL -> sb.append("null")
            is JSONObject -> {
                sb.append('{')
                var first = true
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!first) sb.append(',')
                    first = false
                    writeJsonString(sb, key)
                    sb.append(':')
                    writeJsonValue(sb, value.opt(key))
                }
                sb.append('}')
            }
            is JSONArray -> {
                sb.append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) sb.append(',')
                    writeJsonValue(sb, value.opt(i))
                }
                sb.append(']')
            }
            is String -> writeJsonString(sb, value)
            is Boolean -> sb.append(if (value) "true" else "false")
            is Number -> sb.append(value.toString())
            else -> writeJsonString(sb, value.toString())
        }
    }

    private fun writeJsonString(sb: StringBuilder, s: String) {
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    val code = c.code
                    when {
                        // Valid surrogate pair (emoji etc.): raw UTF-8 is
                        // fine in both JSON and YAML.
                        c.isHighSurrogate() && i + 1 < s.length &&
                            s[i + 1].isLowSurrogate() -> {
                            sb.append(c).append(s[i + 1])
                            i++
                        }
                        // Control chars, DEL, NEL and the Unicode
                        // line/paragraph separators are not allowed raw in
                        // a YAML double-quoted scalar; a lone surrogate
                        // would corrupt the UTF-8 output.
                        code < 0x20 || code == 0x7f || code == 0x85 ||
                            code == 0x2028 || code == 0x2029 ||
                            c.isHighSurrogate() || c.isLowSurrogate() ->
                            sb.append("\\u")
                                .append(code.toString(16).padStart(4, '0'))
                        else -> sb.append(c)
                    }
                }
            }
            i++
        }
        sb.append('"')
    }

    /** One mihomo proxy object, or null when the node cannot run on mihomo. */
    fun buildProxy(d: NodeDetails, name: String): JSONObject? {
        val proto = d.protocol.lowercase()
        if (proto !in EngineSupport.MIHOMO_PROTOCOLS) return null
        if (d.host.isBlank() || d.port !in 1..65535) return null
        val ex = d.extras
        val p = JSONObject()
            .put("name", name)
            .put("server", d.host)
            .put("port", d.port)
            .put("udp", true)
        fun putIf(key: String, value: String) {
            if (value.isNotBlank()) p.put(key, value)
        }
        fun putExtra(key: String, extraKey: String = key) = putIf(key, ex[extraKey].orEmpty())
        fun alpnList(): JSONArray? {
            val parts = d.alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            return if (parts.isEmpty()) null else JSONArray(parts)
        }
        fun tlsCommon(defaultTls: Boolean) {
            // A pbk means the server is a REALITY inbound even when the
            // link said security=tls (some panels do that): without
            // reality-opts the core does plain TLS, gets forwarded to
            // the dest site, and every dial dies with an x509 name
            // mismatch against the fake SNI (1.4.0 device failure).
            val isReality = d.pbk.isNotBlank() &&
                (d.security.equals("reality", ignoreCase = true) ||
                    d.protocol.lowercase() in setOf("vless", "trojan"))
            val tls = when (d.security.lowercase()) {
                "tls", "reality" -> true
                "none", "" -> defaultTls
                else -> defaultTls
            } || isReality
            if (tls) {
                p.put("tls", true)
                putIf("servername", d.sni.ifBlank { d.host })
                // REALITY is based on uTLS: mihomo refuses to dial
                // without a client-fingerprint, and rejects values
                // outside its whitelist (even "Chrome") at dial time.
                // Sanitize exactly like the Xray builder.
                val fp = d.fp.trim().lowercase()
                putIf(
                    "client-fingerprint",
                    if (fp in VALID_FINGERPRINTS) fp else if (isReality) "chrome" else "",
                )
                // Xray's realitySettings carries no ALPN; match it so
                // the ClientHello shape is the same on both engines.
                if (!isReality) alpnList()?.let { p.put("alpn", it) }
                if (d.skipCertVerify) p.put("skip-cert-verify", true)
                putIf("fingerprint", SubParser.normalizeCertPin(d.pcs))
                // Fake-SNI nodes: SNI is a cover name (e.g. graphs.4cdn.de)
                // while the presented cert is for another name carried in
                // the link's vcn param. Xray maps it to
                // verifyPeerCertByName; mihomo's equivalent is
                // name-cert-verify. Dropping it made every dial die with
                // "x509: certificate is valid for *.google.com, ... not
                // graphs.4cdn.de" while Xray connected fine (1.3.9
                // device failure).
                putIf("name-cert-verify", d.vcn)
            }
            if (isReality) {
                p.put(
                    "reality-opts",
                    JSONObject()
                        .put("public-key", SubParser.normalizeRealityKey(d.pbk))
                        .apply {
                            if (d.sid.isNotBlank()) {
                                put("short-id", d.sid.trim().lowercase().removePrefix("0x"))
                            }
                            if (d.spx.startsWith("/")) put("spider-x", d.spx)
                        },
                )
            }
        }
        fun transport(): Boolean {
            when (d.net.lowercase()) {
                "", "tcp", "raw" -> Unit
                "ws", "websocket" -> {
                    p.put("network", "ws")
                    val opts = JSONObject().put("path", d.path.ifBlank { "/" })
                    if (d.hostHeader.isNotBlank()) {
                        opts.put("headers", JSONObject().put("Host", d.hostHeader))
                    }
                    p.put("ws-opts", opts)
                }
                "grpc" -> {
                    p.put("network", "grpc")
                    val svc = d.serviceName.ifBlank { d.path.trim('/') }
                    if (svc.isNotBlank()) {
                        p.put("grpc-opts", JSONObject().put("grpc-service-name", svc))
                    }
                }
                "h2", "http" -> {
                    p.put("network", "h2")
                    val opts = JSONObject().put("path", d.path.ifBlank { "/" })
                    if (d.hostHeader.isNotBlank()) {
                        opts.put("host", JSONArray().put(d.hostHeader))
                    }
                    p.put("h2-opts", opts)
                }
                "xhttp", "splithttp" -> {
                    p.put("network", "xhttp")
                    val opts = JSONObject().put("path", d.path.ifBlank { "/" })
                    if (d.hostHeader.isNotBlank()) opts.put("host", d.hostHeader)
                    if (d.mode.isNotBlank()) opts.put("mode", d.mode)
                    p.put("xhttp-opts", opts)
                }
                "httpupgrade" -> {
                    p.put("network", "ws")
                    val opts = JSONObject()
                        .put("path", d.path.ifBlank { "/" })
                        .put("v2ray-http-upgrade", true)
                    if (d.hostHeader.isNotBlank()) {
                        opts.put("headers", JSONObject().put("Host", d.hostHeader))
                    }
                    p.put("ws-opts", opts)
                }
                else -> return false
            }
            return true
        }

        when (proto) {
            "vless" -> {
                val uuid = d.uuid.ifBlank { d.secret }
                if (uuid.isBlank()) return null
                p.put("type", "vless").put("uuid", uuid)
                putIf("flow", d.flow)
                if (d.encryption.isNotBlank() && !d.encryption.equals("none", ignoreCase = true)) {
                    putIf("encryption", d.encryption)
                }
                tlsCommon(defaultTls = false)
                if (d.security.equals("reality", ignoreCase = true) && d.pbk.isBlank()) return null
                if (!realityShapeUsable(d)) return null
                if (!transport()) return null
                if (p.optString("network").isEmpty() && d.net.lowercase() !in setOf("", "tcp", "raw")) return null
            }
            "vmess" -> {
                val uuid = d.uuid.ifBlank { d.secret }
                if (uuid.isBlank()) return null
                p.put("type", "vmess").put("uuid", uuid)
                    .put("alterId", d.alterId)
                    .put("cipher", d.cipher.ifBlank { "auto" })
                tlsCommon(defaultTls = false)
                if (!transport()) return null
            }
            "trojan" -> {
                val pw = d.password.ifBlank { d.secret }
                if (pw.isEmpty()) return null
                p.put("type", "trojan").put("password", pw)
                tlsCommon(defaultTls = true)
                if (d.security.equals("reality", ignoreCase = true) && d.pbk.isBlank()) return null
                if (!realityShapeUsable(d)) return null
                if (!transport()) return null
            }
            "shadowsocks" -> {
                if (d.method.isBlank() || d.password.isEmpty()) return null
                p.put("type", "ss").put("cipher", d.method).put("password", d.password)
                putExtra("plugin")
                val pluginOpts = ex["plugin-opts"].orEmpty()
                if (pluginOpts.isNotBlank()) {
                    // plugin-opts arrives as k=v;k=v from share links / Clash.
                    val opts = JSONObject()
                    pluginOpts.split(';').forEach { part ->
                        val kv = part.split('=', limit = 2)
                        if (kv.size == 2 && kv[0].isNotBlank()) opts.put(kv[0].trim(), kv[1].trim())
                    }
                    if (opts.length() > 0) p.put("plugin-opts", opts)
                }
            }
            "hysteria2" -> {
                val pw = d.password.ifBlank { d.secret }
                if (pw.isEmpty()) return null
                p.put("type", "hysteria2").put("password", pw)
                putIf("sni", d.sni.ifBlank { d.host })
                if (d.skipCertVerify) p.put("skip-cert-verify", true)
                putIf("fingerprint", SubParser.normalizeCertPin(d.pcs))
                putIf("name-cert-verify", d.vcn)
                putIf("obfs", d.obfs)
                putIf("obfs-password", d.obfsPassword)
                putIf("ports", d.portHopping)
                p.put("alpn", alpnList() ?: JSONArray().put("h3"))
            }
            "tuic" -> {
                val uuid = d.uuid.ifBlank { d.username }
                val pw = d.password.ifBlank { d.secret }
                if (uuid.isBlank() || pw.isEmpty()) return null
                p.put("type", "tuic").put("uuid", uuid).put("password", pw)
                putIf("sni", d.sni.ifBlank { d.host })
                p.put("alpn", alpnList() ?: JSONArray().put("h3"))
                if (d.skipCertVerify) p.put("skip-cert-verify", true)
                putIf("fingerprint", SubParser.normalizeCertPin(d.pcs))
                putIf("name-cert-verify", d.vcn)
                putExtra("congestion-controller")
                putExtra("udp-relay-mode")
                putExtra("reduce-rtt")
                putExtra("heartbeat-interval")
                putExtra("disable-sni")
                putExtra("max-udp-relay-packet-size")
            }
            "anytls" -> {
                val pw = d.password.ifBlank { d.secret }
                if (pw.isEmpty()) return null
                p.put("type", "anytls").put("password", pw)
                putIf("sni", d.sni.ifBlank { d.host })
                alpnList()?.let { p.put("alpn", it) }
                if (d.skipCertVerify) p.put("skip-cert-verify", true)
                putIf("fingerprint", SubParser.normalizeCertPin(d.pcs))
                putIf("name-cert-verify", d.vcn)
                putExtra("idle-session-check-interval")
                putExtra("idle-session-timeout")
                putExtra("min-idle-session")
            }
            "wireguard", "amneziawg" -> {
                val priv = ex["private-key"].orEmpty()
                val pub = ex["public-key"].orEmpty().ifBlank { d.pbk }
                if (priv.isBlank() || pub.isBlank()) return null
                p.put("type", "wireguard")
                    .put("private-key", priv)
                    .put("public-key", pub)
                putExtra("pre-shared-key")
                putIf("ip", ex["ip"].orEmpty().ifBlank { "172.16.0.2/32" })
                putExtra("ipv6")
                putExtra("mtu")
                putExtra("persistent-keepalive")
                val allowed = ex["allowed-ips"].orEmpty()
                if (allowed.isNotBlank()) {
                    p.put(
                        "allowed-ips",
                        JSONArray(allowed.split(',').map { it.trim() }.filter { it.isNotEmpty() }),
                    )
                }
                val reserved = ex["reserved"].orEmpty()
                if (reserved.isNotBlank()) {
                    val parts = reserved.split(',').mapNotNull { it.trim().toIntOrNull() }
                    if (parts.isNotEmpty()) p.put("reserved", JSONArray(parts))
                }
                if (proto == "amneziawg") {
                    val awg = JSONObject()
                    for (k in listOf("jc", "jmin", "jmax", "s1", "s2", "h1", "h2", "h3", "h4")) {
                        ex[k]?.toIntOrNull()?.let { awg.put(k, it) }
                    }
                    if (awg.length() > 0) p.put("amnezia-wg-option", awg)
                }
                p.put("remote-dns-resolve", true)
            }
            "ssr" -> {
                if (d.method.isBlank() || d.password.isEmpty()) return null
                p.put("type", "ssr").put("cipher", d.method).put("password", d.password)
                putIf("protocol", ex["protocol"].orEmpty().ifBlank { "origin" })
                putExtra("protocol-param")
                putIf("obfs", ex["obfs"].orEmpty().ifBlank { d.obfs.ifBlank { "plain" } })
                putIf("obfs-param", ex["obfs-param"].orEmpty().ifBlank { d.obfsPassword })
            }
            "mieru" -> {
                val user = d.username
                val pw = d.password.ifBlank { d.secret }
                if (user.isBlank() || pw.isEmpty()) return null
                p.put("type", "mieru").put("username", user).put("password", pw)
                putIf("transport", ex["transport"].orEmpty().ifBlank { "TCP" }.uppercase())
                putExtra("multiplexing")
                putIf("port-range", d.portHopping)
            }
            "socks5" -> {
                p.put("type", "socks5")
                putIf("username", d.username)
                putIf("password", d.password.ifBlank { d.secret })
                if (d.security.equals("tls", ignoreCase = true)) {
                    p.put("tls", true)
                    if (d.skipCertVerify) p.put("skip-cert-verify", true)
                }
            }
            "http" -> {
                p.put("type", "http")
                putIf("username", d.username)
                putIf("password", d.password.ifBlank { d.secret })
                if (d.security.equals("tls", ignoreCase = true)) {
                    p.put("tls", true)
                    putIf("sni", d.sni.ifBlank { d.host })
                    if (d.skipCertVerify) p.put("skip-cert-verify", true)
                    putIf("name-cert-verify", d.vcn)
                }
            }
            else -> return null
        }
        return p
    }
}
