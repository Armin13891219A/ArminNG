package app.subscanner.android.core

import org.json.JSONArray
import org.json.JSONObject

data class BuiltBatch(
    val json: String,
    val entries: List<Pair<Int, ParsedNode>>,
)

object XrayConfigBuilder {

    private val VALID_XHTTP_MODES = setOf("auto", "packet-up", "stream-up", "stream-one")
    private val EVEN_HEX_SID_REGEX = Regex("^([0-9a-fA-F]{2}){1,8}$")
    private val VALID_VLESS_FLOWS = setOf("xtls-rprx-vision", "xtls-rprx-vision-udp443")
    private val VALID_TLS_FINGERPRINTS = setOf(
        "chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized",
    )
    private val VALID_SS_METHODS = setOf(
        "aes-128-gcm",
        "aes-256-gcm",
        "chacha20-poly1305",
        "chacha20-ietf-poly1305",
        "xchacha20-poly1305",
        "xchacha20-ietf-poly1305",
        "none",
        "plain",
        "2022-blake3-aes-128-gcm",
        "2022-blake3-aes-256-gcm",
        "2022-blake3-chacha20-poly1305",
    )
    private val UNSUPPORTED_TRANSPORTS = setOf("h2", "h3", "http", "quic")

    /**
     * Builds an Xray-core v26.12.22+ compatible outbound JSON object.
     * Note: Xray v26 removed legacy nested `vnext`/`servers` arrays and `tlsSettings.allowInsecure`.
     */
    fun buildOutbound(
        details: NodeDetails,
        tag: String,
        allowInsecure: Boolean = false,
    ): JSONObject? {
        val proto = details.protocol
        val host = details.host.trim()
        val port = details.port
        if (host.isEmpty() || port !in 1..65535) return null

        if (proto == "shadowsocks") {
            val method = details.method.trim().lowercase()
            if (method.isEmpty() || details.password.isEmpty() || method !in VALID_SS_METHODS) return null
            return JSONObject().apply {
                put("tag", tag)
                put("protocol", "shadowsocks")
                put(
                    "settings",
                    JSONObject().apply {
                        put("address", host)
                        put("port", port)
                        put("method", method)
                        put("password", details.password)
                    },
                )
            }
        }

        if (proto == "hysteria2") {
            if (details.secret.isEmpty()) return null
            return JSONObject().apply {
                put("tag", tag)
                put("protocol", "hysteria")
                put(
                    "settings",
                    JSONObject().apply {
                        put("version", 2)
                        put("address", host)
                        put("port", port)
                    },
                )
                put(
                    "streamSettings",
                    JSONObject().apply {
                        put("network", "hysteria")
                        put(
                            "hysteriaSettings",
                            JSONObject().apply {
                                put("version", 2)
                                put("auth", details.secret)
                            },
                        )
                        put("security", "tls")
                        put(
                            "tlsSettings",
                            buildTlsSettings(
                                sni = details.sni.ifEmpty { host },
                                fp = "",
                                alpnList = listOf("h3"),
                                pcs = details.pcs,
                                vcn = details.vcn,
                            ),
                        )
                    },
                )
            }
        }

        val net = details.net.trim().lowercase().ifEmpty { "tcp" }
        if (net in UNSUPPORTED_TRANSPORTS) return null
        val security = details.security.trim().lowercase().ifEmpty { "none" }
        if (security == "xtls") return null

        val sni = details.sni.ifEmpty { host }
        val hostHeader = details.hostHeader.trim()
        val path = details.path.ifEmpty { "/" }
        val fp = sanitizeFingerprint(details.fp)
        val alpnList = details.alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }

        val stream = JSONObject()
        when (net) {
            "ws", "websocket" -> {
                val ws = JSONObject().put("path", path)
                if (hostHeader.isNotEmpty()) {
                    ws.put("host", hostHeader)
                }
                stream.put("network", "ws").put("wsSettings", ws)
            }
            "httpupgrade" -> {
                val hu = JSONObject().put("path", path)
                if (hostHeader.isNotEmpty()) hu.put("host", hostHeader)
                stream.put("network", "httpupgrade").put("httpupgradeSettings", hu)
            }
            "xhttp", "splithttp" -> {
                val xh = JSONObject().put("path", path)
                if (hostHeader.isNotEmpty()) xh.put("host", hostHeader)
                val mode = details.mode.trim().lowercase()
                if (mode in VALID_XHTTP_MODES) xh.put("mode", mode)
                stream.put("network", "xhttp").put("xhttpSettings", xh)
            }
            "grpc" -> {
                stream.put("network", "grpc")
                    .put("grpcSettings", JSONObject().put("serviceName", details.serviceName))
            }
            "tcp", "raw" -> {
                stream.put("network", "raw")
                if (details.headerType == "http") {
                    val req = JSONObject().put("path", JSONArray().put(path))
                    if (hostHeader.isNotEmpty()) {
                        req.put("headers", JSONObject().put("Host", JSONArray().put(hostHeader)))
                    }
                    stream.put(
                        "rawSettings",
                        JSONObject().put(
                            "header",
                            JSONObject().put("type", "http").put("request", req),
                        ),
                    )
                }
            }
            else -> return null
        }

        when (security) {
            "reality" -> {
                val pbk = details.pbk.trim()
                val rawSid = details.sid.trim()
                if (pbk.isEmpty() || sni.isEmpty() || pbk.any { it.isWhitespace() }) return null
                if (rawSid.isNotEmpty() && !EVEN_HEX_SID_REGEX.matches(rawSid)) return null
                val rcfg = JSONObject().apply {
                    put("serverName", sni)
                    put("fingerprint", fp)
                    put("publicKey", pbk)
                    put("shortId", rawSid)
                    if (details.spx.startsWith("/")) put("spiderX", details.spx)
                }
                stream.put("security", "reality").put("realitySettings", rcfg)
            }
            "tls" -> {
                // Never emit removed `allowInsecure` in Xray v26+; support official `pcs`/`vcn` pinning if provided.
                stream.put("security", "tls").put(
                    "tlsSettings",
                    buildTlsSettings(
                        sni = sni,
                        fp = fp,
                        alpnList = alpnList,
                        pcs = details.pcs,
                        vcn = details.vcn,
                    ),
                )
            }
            "none" -> stream.put("security", "none")
            else -> return null
        }

        return when (proto) {
            "vless" -> {
                if (details.secret.isEmpty()) return null
                val settings = JSONObject().apply {
                    put("address", host)
                    put("port", port)
                    put("id", details.secret)
                    put("encryption", details.encryption.ifEmpty { "none" })
                    val flow = details.flow.trim()
                    if (flow in VALID_VLESS_FLOWS && (net == "tcp" || net == "raw") && security in setOf("tls", "reality")) {
                        put("flow", flow)
                    }
                }
                JSONObject().apply {
                    put("tag", tag)
                    put("protocol", "vless")
                    put("settings", settings)
                    put("streamSettings", stream)
                }
            }
            "vmess" -> {
                if (details.uuid.isEmpty()) return null
                val settings = JSONObject().apply {
                    put("address", host)
                    put("port", port)
                    put("id", details.uuid)
                    put("security", details.cipher.ifEmpty { "auto" })
                }
                JSONObject().apply {
                    put("tag", tag)
                    put("protocol", "vmess")
                    put("settings", settings)
                    put("streamSettings", stream)
                }
            }
            "trojan" -> {
                if (details.secret.isEmpty()) return null
                val settings = JSONObject().apply {
                    put("address", host)
                    put("port", port)
                    put("password", details.secret)
                }
                JSONObject().apply {
                    put("tag", tag)
                    put("protocol", "trojan")
                    put("settings", settings)
                    put("streamSettings", stream)
                }
            }
            else -> null
        }
    }

    private fun sanitizeFingerprint(raw: String): String {
        val fp = raw.trim().lowercase()
        return if (fp in VALID_TLS_FINGERPRINTS) fp else "chrome"
    }

    private fun buildTlsSettings(
        sni: String,
        fp: String,
        alpnList: List<String>,
        pcs: String,
        vcn: String,
    ): JSONObject = JSONObject().apply {
        if (sni.isNotEmpty()) put("serverName", sni)
        if (fp.isNotEmpty()) put("fingerprint", fp)
        if (alpnList.isNotEmpty()) put("alpn", JSONArray(alpnList))
        val pin = pcs.trim()
        if (pin.isNotEmpty()) put("pinnedPeerCertSha256", pin)
        val verifyName = vcn.trim()
        if (verifyName.isNotEmpty()) put("verifyPeerCertByName", verifyName)
    }

    fun buildBatch(
        entries: List<Pair<Int, ParsedNode>>,
        allowInsecure: Boolean,
    ): BuiltBatch? {
        val inbounds = JSONArray()
        val outbounds = JSONArray()
        val rules = JSONArray()
        val activeEntries = ArrayList<Pair<Int, ParsedNode>>(entries.size)

        for ((port, node) in entries) {
            val idx = inbounds.length()
            val out = buildOutbound(node.details, "out_$idx", allowInsecure) ?: continue
            inbounds.put(
                JSONObject().apply {
                    put("tag", "in_$idx")
                    put("listen", "127.0.0.1")
                    put("port", port)
                    put("protocol", "socks")
                    put(
                        "settings",
                        JSONObject().apply {
                            put("auth", "noauth")
                            put("udp", false)
                        },
                    )
                },
            )
            outbounds.put(out)
            rules.put(
                JSONObject().apply {
                    put("type", "field")
                    put("inboundTag", JSONArray().put("in_$idx"))
                    put("outboundTag", "out_$idx")
                },
            )
            activeEntries.add(port to node)
        }

        if (outbounds.length() == 0) return null
        outbounds.put(JSONObject().put("tag", "direct").put("protocol", "freedom"))

        val json = JSONObject().apply {
            put("log", JSONObject().put("loglevel", "none"))
            put("inbounds", inbounds)
            put("outbounds", outbounds)
            put(
                "routing",
                JSONObject().apply {
                    put("domainStrategy", "AsIs")
                    put("rules", rules)
                },
            )
        }.toString()
        return BuiltBatch(json = json, entries = activeEntries)
    }

    fun buildBatchConfig(
        entries: List<Pair<Int, ParsedNode>>,
        allowInsecure: Boolean,
    ): String? = buildBatch(entries, allowInsecure)?.json

    /**
     * Builds a full Xray-core v26.12.22 native TUN VPN configuration with:
     * - Built-in `tun` inbound reading `xray.tun.fd` from Android `VpnService`
     * - Remote DNS via DoH through `proxy` (prevents ISP DNS poisoning)
     * - Private/LAN direct bypass
     * - Per-outbound uplink/downlink traffic counters for `queryAllOutboundTrafficStats()`
     */
    fun buildSocksBridgeVpnConfig(
        socksHost: String = "127.0.0.1",
        socksPort: Int = 10810,
        mtu: Int = 1400,
        routingMode: RoutingMode = RoutingMode.BYPASS_LAN,
        dnsPreset: DnsPreset = DnsPreset.CLOUDFLARE,
        customDohUrl: String = "",
        bypassDomains: String = "",
        blockQuic: Boolean = true,
        enableLocalProxy: Boolean = false,
        speedTestPort: Int = 0,
        speedTestUser: String = "",
        speedTestPass: String = "",
    ): String {
        val socksOutbound = JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "socks")
            put(
                "settings",
                JSONObject().apply {
                    put("address", socksHost)
                    put("port", socksPort)
                    put("udp", true)
                },
            )
        }
        return buildVpnConfigFromOutbound(
            proxyOutbound = socksOutbound,
            useFragment = false,
            mtu = mtu,
            routingMode = routingMode,
            dnsPreset = dnsPreset,
            customDohUrl = customDohUrl,
            bypassDomains = bypassDomains,
            blockQuic = blockQuic,
            enableLocalProxy = enableLocalProxy,
            speedTestPort = speedTestPort,
            speedTestUser = speedTestUser,
            speedTestPass = speedTestPass,
        )
    }

    fun buildVpnConfig(
        details: NodeDetails,
        mtu: Int = 1400,
        routingMode: RoutingMode = RoutingMode.BYPASS_LAN,
        dnsPreset: DnsPreset = DnsPreset.CLOUDFLARE,
        customDohUrl: String = "",
        bypassDomains: String = "",
        blockQuic: Boolean = true,
        tlsFragment: Boolean = false,
        enableLocalProxy: Boolean = false,
        speedTestPort: Int = 0,
        speedTestUser: String = "",
        speedTestPass: String = "",
    ): String? {
        val proxyOutbound = buildOutbound(details, "proxy", allowInsecure = false) ?: return null

        // Optional anti-DPI TLS Hello fragmentation via Xray freedom fragment outbound + dialerProxy
        val useFragment = tlsFragment &&
            details.security.lowercase() in setOf("tls", "reality") &&
            details.protocol.lowercase() !in setOf("hysteria", "hysteria2") &&
            proxyOutbound.optString("protocol").lowercase() != "hysteria"
        if (useFragment) {
            val stream = proxyOutbound.optJSONObject("streamSettings")
            if (stream != null) {
                val sockopt = stream.optJSONObject("sockopt") ?: JSONObject()
                sockopt.put("dialerProxy", "fragment")
                stream.put("sockopt", sockopt)
            }
        }
        return buildVpnConfigFromOutbound(
            proxyOutbound = proxyOutbound,
            useFragment = useFragment,
            mtu = mtu,
            routingMode = routingMode,
            dnsPreset = dnsPreset,
            customDohUrl = customDohUrl,
            bypassDomains = bypassDomains,
            blockQuic = blockQuic,
            enableLocalProxy = enableLocalProxy,
            speedTestPort = speedTestPort,
            speedTestUser = speedTestUser,
            speedTestPass = speedTestPass,
        )
    }

    private fun buildVpnConfigFromOutbound(
        proxyOutbound: JSONObject,
        useFragment: Boolean,
        mtu: Int,
        routingMode: RoutingMode,
        dnsPreset: DnsPreset,
        customDohUrl: String,
        bypassDomains: String,
        blockQuic: Boolean,
        enableLocalProxy: Boolean,
        speedTestPort: Int = 0,
        speedTestUser: String = "",
        speedTestPass: String = "",
    ): String {
        val safeMtu = mtu.coerceIn(1280, 1500)

        val statsPolicy = JSONObject().put(
            "system",
            JSONObject()
                .put("statsOutboundUplink", true)
                .put("statsOutboundDownlink", true),
        )

        val cleanDoh = customDohUrl.trim().takeIf {
            it.startsWith("https://") && !it.any(Char::isWhitespace)
        }
        // 1.2.7: DoH only — the plain-IP fallback added per-hostname
        // stalls when UDP/53 relayed poorly through the exit. The
        // dns-internal tag + routing rule below pin resolver traffic
        // to `proxy` explicitly instead of first-outbound fallback.
        val dnsServers = JSONArray().apply {
            if (cleanDoh != null) put(cleanDoh)
            if (cleanDoh == null || cleanDoh != dnsPreset.dohUrl) put(dnsPreset.dohUrl)
        }
        val dnsConfig = JSONObject()
            .put("tag", "dns-internal")
            .put("queryStrategy", "UseIPv4")
            .put("servers", dnsServers)

        val inbounds = JSONArray().put(
            JSONObject()
                .put("tag", "tun-in")
                .put("protocol", "tun")
                .put(
                    "settings",
                    JSONObject()
                        .put("name", "tun0")
                        .put("mtu", safeMtu),
                )
                .put(
                    "sniffing",
                    JSONObject()
                        .put("enabled", true)
                        .put("destOverride", JSONArray().put("http").put("tls").put("quic")),
                ),
        )

        val activeInboundTags = JSONArray().put("tun-in")
        if (enableLocalProxy) {
            inbounds.put(
                JSONObject()
                    .put("tag", "socks-in")
                    .put("port", 10808)
                    .put("listen", "127.0.0.1")
                    .put("protocol", "socks")
                    .put("settings", JSONObject().put("udp", true)),
            )
            inbounds.put(
                JSONObject()
                    .put("tag", "http-in")
                    .put("port", 10809)
                    .put("listen", "127.0.0.1")
                    .put("protocol", "http"),
            )
            activeInboundTags.put("socks-in").put("http-in")
        }

        // Internal speed-test inbound. The app itself is excluded from the
        // TUN, so this authenticated loopback SOCKS5 listener is how the
        // speed test really travels through the tunnel. Credentials are
        // random per process (see VpnManager) and the routing rule below
        // pins this inbound to `proxy`, bypassing LAN/Iran direct rules.
        val speedTestEnabled = speedTestPort in 1..65535 &&
            speedTestUser.isNotEmpty() && speedTestPass.isNotEmpty()
        if (speedTestEnabled) {
            val account = JSONObject()
                .put("user", speedTestUser)
                .put("pass", speedTestPass)
            inbounds.put(
                JSONObject()
                    .put("tag", "speed-in")
                    .put("port", speedTestPort)
                    .put("listen", "127.0.0.1")
                    .put("protocol", "socks")
                    .put(
                        "settings",
                        JSONObject()
                            .put("auth", "password")
                            // Xray docs name this `users`; several clients
                            // emit `accounts`. Send both with the same
                            // account so either core build accepts it.
                            .put("users", JSONArray().put(account))
                            .put("accounts", JSONArray().put(account))
                            .put("udp", false),
                    ),
            )
            // Deliberately NOT in activeInboundTags: bypass/QUIC rules must
            // never claim speed-test traffic; the explicit rule below pins
            // it to `proxy`.
        }

        val outbounds = JSONArray()
            .put(proxyOutbound)
            .put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
            .put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
            .put(JSONObject().put("tag", "dns-out").put("protocol", "dns"))
        if (useFragment) {
            outbounds.put(
                JSONObject()
                    .put("tag", "fragment")
                    .put("protocol", "freedom")
                    .put(
                        "settings",
                        JSONObject().put(
                            "fragment",
                            JSONObject()
                                .put("packets", "tlshello")
                                .put("length", "100-200")
                                .put("interval", "10-20"),
                        ),
                    ),
            )
        }

        val rules = JSONArray()
            .put(
                JSONObject()
                    .put("type", "field")
                    .put("inboundTag", JSONArray().put("dns-internal"))
                    .put("outboundTag", "proxy"),
            )
            .put(
                JSONObject()
                    .put("type", "field")
                    .put("inboundTag", JSONArray().put("tun-in"))
                    .put("port", "53")
                    .put("outboundTag", "dns-out"),
            )

        if (speedTestEnabled) {
            rules.put(
                JSONObject()
                    .put("type", "field")
                    .put("inboundTag", JSONArray().put("speed-in"))
                    .put("outboundTag", "proxy"),
            )
        }

        // Disable QUIC: drop UDP/443 so browsers/apps fall back to faster, stabler TCP over the tunnel
        if (blockQuic) {
            rules.put(
                JSONObject()
                    .put("type", "field")
                    .put("inboundTag", activeInboundTags)
                    .put("network", "udp")
                    .put("port", "443")
                    .put("outboundTag", "block"),
            )
        }

        // 1.2.7: IPv6 is captured by the TUN now; loopback/link-local/ULA
        // must stay direct, never proxied.
        rules.put(
            JSONObject()
                .put("type", "field")
                .put("inboundTag", activeInboundTags)
                .put(
                    "ip",
                    JSONArray()
                        .put("::1/128")
                        .put("fe80::/10")
                        .put("fc00::/7"),
                )
                .put("outboundTag", "direct"),
        )

        if (routingMode == RoutingMode.BYPASS_LAN || routingMode == RoutingMode.BYPASS_IRAN) {
            rules.put(
                JSONObject()
                    .put("type", "field")
                    .put("inboundTag", activeInboundTags)
                    .put(
                        "ip",
                        JSONArray()
                            .put("10.0.0.0/8")
                            .put("127.0.0.0/8")
                            .put("169.254.0.0/16")
                            .put("172.16.0.0/12")
                            .put("192.168.0.0/16")
                            .put("224.0.0.0/4"),
                    )
                    .put("outboundTag", "direct"),
            )
        }

        if (routingMode == RoutingMode.BYPASS_IRAN) {
            // Pure Xray regexp bypass for .ir domains without bundling bulky geoip.dat/geosite.dat
            rules.put(
                JSONObject()
                    .put("type", "field")
                    .put("inboundTag", activeInboundTags)
                    .put("domain", JSONArray().put("regexp:\\.ir$"))
                    .put("outboundTag", "direct"),
            )
        }

        val extraDomains = parseBypassDomains(bypassDomains)
        if (extraDomains.isNotEmpty()) {
            val domArr = JSONArray()
            extraDomains.forEach { domArr.put("domain:$it") }
            rules.put(
                JSONObject()
                    .put("type", "field")
                    .put("inboundTag", activeInboundTags)
                    .put("domain", domArr)
                    .put("outboundTag", "direct"),
            )
        }

        rules.put(
            JSONObject()
                .put("type", "field")
                .put("inboundTag", activeInboundTags)
                .put("outboundTag", "proxy"),
        )

        val strategy = if (routingMode == RoutingMode.BYPASS_IRAN || extraDomains.isNotEmpty()) {
            "IPIfNonMatch"
        } else {
            "AsIs"
        }

        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("stats", JSONObject())
            .put("policy", statsPolicy)
            .put("dns", dnsConfig)
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            .put(
                "routing",
                JSONObject()
                    .put("domainStrategy", strategy)
                    .put("rules", rules),
            )
            .toString()
    }

    fun parseBypassDomains(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val domainRegex = Regex("^[a-z0-9.-]+\\.[a-z]{2,}$")
        return raw.split(',', ';', '\n', ' ')
            .map { it.trim().lowercase().removePrefix("http://").removePrefix("https://").substringBefore('/').trimEnd('.') }
            .filter { it.isNotEmpty() && domainRegex.matches(it) }
            .distinct()
    }

    /**
     * Parses `CoreController.queryAllOutboundTrafficStats()` output:
     * `"tag,direction,value;tag,direction,value;"` -> `(txUplinkBytes, rxDownlinkBytes)` for `"proxy"`.
     */
    fun parseTrafficStats(raw: String, outboundTag: String = "proxy"): Pair<Long, Long> {
        if (raw.isBlank()) return 0L to 0L
        var tx = 0L
        var rx = 0L
        for (entry in raw.split(";")) {
            if (entry.isBlank()) continue
            val parts = entry.split(",")
            if (parts.size != 3) continue
            if (parts[0] != outboundTag) continue
            val value = parts[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            when (parts[1]) {
                "uplink" -> tx += value
                "downlink" -> rx += value
            }
        }
        return tx to rx
    }
}
