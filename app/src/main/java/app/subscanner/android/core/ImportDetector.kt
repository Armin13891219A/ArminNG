package app.subscanner.android.core

/** What an imported blob (file, QR payload, pasted text) actually is. */
enum class ImportKind {
    /** One or more bare share links (vless://, vmess://, …), nothing else. */
    SHARE_LINKS,

    /** Only http(s) subscription URL(s); the configs live behind the link. */
    SUBSCRIPTION_URL,

    /** Whole-body (or comment-prefixed) Base64 subscription bundle. */
    BASE64_BUNDLE,

    /** Xray / sing-box JSON config or subscription body. */
    JSON_CONFIG,

    /** Clash / Mihomo YAML with a `proxies:` section. */
    CLASH_YAML,

    /** SIP008 Shadowsocks JSON (`{"version":1,"servers":[…]}`). */
    SIP008,

    /** Config links embedded in mixed/prose text. */
    PLAIN_LIST,

    /** WireGuard / AmneziaWG `.conf` profile (runs on the mihomo engine). */
    WIREGUARD_CONF,

    /** OpenVPN `.ovpn` profile — detected, but not a supported protocol. */
    OPENVPN_PROFILE,

    /** Nothing recognizable. */
    UNKNOWN,
}

data class ImportDetection(
    val kind: ImportKind,
    /** Normalized share-link lines, ready for the local-sub pipeline. */
    val configLines: List<String> = emptyList(),
    /** http(s) subscription URLs found outside the config lines. */
    val subscriptionUrls: List<String> = emptyList(),
    /** Non-null when the format is recognized but cannot be imported. */
    val unsupportedReason: String? = null,
) {
    val isUsable: Boolean
        get() = unsupportedReason == null && (configLines.isNotEmpty() || subscriptionUrls.isNotEmpty())
}

/**
 * Auto-detection for the unified import path (file picker, QR scan, paste).
 * Pure and unit-testable: classification only, no I/O. Extraction itself is
 * delegated to [SubParser] so every import route parses configs identically.
 */
object ImportDetector {

    const val OPENVPN_REASON =
        "OpenVPN .ovpn profiles are not supported (supported: VLESS, VMess, Trojan, Shadowsocks, Hysteria2, TUIC, AnyTLS, WireGuard, SSR, Mieru)"

    private val WIREGUARD_SECTION_REGEX = Regex("(?im)^\\s*\\[(Interface|Peer)]\\s*$")
    private val WIREGUARD_KEY_REGEX = Regex("(?im)^\\s*(PrivateKey|PublicKey|AllowedIPs|Endpoint)\\s*=")
    private val OPENVPN_DIRECTIVE_REGEX = Regex(
        "(?im)^\\s*(client|dev\\s+(tun|tap)\\d*|proto\\s+(udp|tcp)(4|6)?(-client)?|remote\\s+\\S+\\s+\\d+|auth-user-pass\\b|resolv-retry\\b|nobind\\b|persist-key\\b|persist-tun\\b|remote-cert-tls\\b|tls-auth\\b|tls-crypt\\b|key-direction\\b|comp-lzo\\b|verb\\s+\\d+)",
    )
    private val OPENVPN_INLINE_REGEX = Regex("(?i)<(ca|cert|key|tls-auth|tls-crypt)>")
    private val URL_ENCODED_SCHEME_REGEX = Regex(
        "(?:vless|vmess|trojan|ss|hy2|hysteria2|tuic|anytls|ssr|mieru|mierus|wireguard|wg|awg|socks5|socks)%3A%2F%2F",
        RegexOption.IGNORE_CASE,
    )

    fun detect(raw: String, fileNameHint: String? = null): ImportDetection {
        return try {
            detectInternal(raw, fileNameHint)
        } catch (_: Throwable) {
            // Parse boundary (incl. StackOverflowError from nested JSON):
            // an unparseable import is UNKNOWN, never a crash.
            ImportDetection(ImportKind.UNKNOWN)
        }
    }

    private fun detectInternal(raw: String, fileNameHint: String?): ImportDetection {
        val text = raw.replace("\uFEFF", "").trim()
        if (text.isEmpty()) return ImportDetection(ImportKind.UNKNOWN)
        val hint = fileNameHint?.trim()?.lowercase().orEmpty()

        // Recognized-but-unsupported VPN profiles first: their bodies can
        // contain hostnames/URLs that must not be mistaken for subscriptions.
        if (isWireGuardConf(text, hint)) {
            val uri = SubParser.parseWireGuardConfToUri(text)
            return if (uri != null) {
                ImportDetection(ImportKind.WIREGUARD_CONF, configLines = listOf(uri))
            } else {
                ImportDetection(
                    ImportKind.WIREGUARD_CONF,
                    unsupportedReason = "WireGuard .conf is missing PrivateKey, PublicKey or Endpoint",
                )
            }
        }
        if (isOpenVpnProfile(text, hint)) {
            return ImportDetection(ImportKind.OPENVPN_PROFILE, unsupportedReason = OPENVPN_REASON)
        }

        // JSON family: SIP008 has its own shape, everything else goes
        // through SubParser's Xray/sing-box extraction.
        if (text.startsWith("{") || text.startsWith("[")) {
            if (SubParser.isSip008Body(text)) {
                // extractConfigLines merges SIP008 with any plain links /
                // structured sections present in the same body.
                return ImportDetection(
                    ImportKind.SIP008,
                    configLines = SubParser.extractConfigLines(text),
                )
            }
            val jsonLines = SubParser.extractConfigLines(text)
            return if (jsonLines.isNotEmpty()) {
                ImportDetection(ImportKind.JSON_CONFIG, configLines = jsonLines)
            } else {
                ImportDetection(ImportKind.UNKNOWN)
            }
        }

        if (text.contains("proxies:", ignoreCase = true)) {
            val yamlLines = SubParser.extractConfigLines(text)
            if (yamlLines.isNotEmpty()) {
                return ImportDetection(ImportKind.CLASH_YAML, configLines = yamlLines)
            }
        }

        val configLines = SubParser.extractConfigLines(text)
        if (configLines.isNotEmpty()) {
            val kind = when {
                isBase64Bundle(text) -> ImportKind.BASE64_BUNDLE
                isPureShareLinks(text) -> ImportKind.SHARE_LINKS
                else -> ImportKind.PLAIN_LIST
            }
            return ImportDetection(
                kind = kind,
                configLines = configLines,
                subscriptionUrls = subscriptionUrlsOutsideConfigs(text),
            )
        }

        val subUrls = SubParser.extractSubscriptionUrls(text)
        if (subUrls.isNotEmpty()) {
            return ImportDetection(ImportKind.SUBSCRIPTION_URL, subscriptionUrls = subUrls)
        }

        return ImportDetection(ImportKind.UNKNOWN)
    }

    private fun isWireGuardConf(text: String, hint: String): Boolean {
        val sections = WIREGUARD_SECTION_REGEX.findAll(text).count()
        val keys = WIREGUARD_KEY_REGEX.findAll(text).count()
        return when {
            sections >= 1 && keys >= 1 -> true
            hint.endsWith(".conf") && sections >= 1 -> true
            else -> false
        }
    }

    private fun isOpenVpnProfile(text: String, hint: String): Boolean {
        val directives = OPENVPN_DIRECTIVE_REGEX.findAll(text).count()
        val inline = OPENVPN_INLINE_REGEX.containsMatchIn(text)
        return when {
            hint.endsWith(".ovpn") && (directives >= 1 || inline) -> true
            directives >= 3 -> true
            directives >= 2 && inline -> true
            else -> false
        }
    }

    /** True when the payload itself is Base64 (optionally comment-prefixed). */
    private fun isBase64Bundle(text: String): Boolean {
        if (SubParser.SUPPORTED_SCHEMES.any { text.contains(it, ignoreCase = true) }) return false
        if (URL_ENCODED_SCHEME_REGEX.containsMatchIn(text)) return false
        val body = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .joinToString("")
        if (body.length < 40 || body.any { it.isWhitespace() }) return false
        if (!body.all { it.isLetterOrDigit() || it in "+/=_-" }) return false
        val decoded = SubParser.safeBase64Decode(body).trim()
        return SubParser.SUPPORTED_SCHEMES.any { decoded.contains(it, ignoreCase = true) } ||
            decoded.startsWith("{") || decoded.startsWith("[") ||
            decoded.contains("proxies:", ignoreCase = true)
    }

    /** True when every meaningful line is itself a share link. */
    private fun isPureShareLinks(text: String): Boolean {
        val lines = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .toList()
        if (lines.isEmpty()) return false
        return lines.all { line ->
            SubParser.SUPPORTED_SCHEMES.any { line.startsWith(it, ignoreCase = true) } ||
                URL_ENCODED_SCHEME_REGEX.containsMatchIn(line)
        }
    }

    /**
     * Subscription URLs living next to config links. Lines that are configs
     * themselves are excluded first so an https:// inside a config remark or
     * path is never promoted to a subscription.
     */
    private fun subscriptionUrlsOutsideConfigs(text: String): List<String> {
        val nonConfigText = text.lineSequence()
            .filterNot { line ->
                val tx = line.trim()
                SubParser.SUPPORTED_SCHEMES.any { tx.startsWith(it, ignoreCase = true) }
            }
            .joinToString("\n")
        return SubParser.extractSubscriptionUrls(nonConfigText)
    }
}
