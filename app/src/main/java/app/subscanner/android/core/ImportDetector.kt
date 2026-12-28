package app.subscanner.android.core

import org.json.JSONObject
import java.net.URLEncoder
import java.util.Base64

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

    /** WireGuard `.conf` profile — detected, but not a supported protocol. */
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

    const val WIREGUARD_REASON =
        "WireGuard .conf profiles are not supported (supported: VLESS, VMess, Trojan, Shadowsocks, Hysteria2)"
    const val OPENVPN_REASON =
        "OpenVPN .ovpn profiles are not supported (supported: VLESS, VMess, Trojan, Shadowsocks, Hysteria2)"

    private val WIREGUARD_SECTION_REGEX = Regex("(?im)^\\s*\\[(Interface|Peer)]\\s*$")
    private val WIREGUARD_KEY_REGEX = Regex("(?im)^\\s*(PrivateKey|PublicKey|AllowedIPs|Endpoint)\\s*=")
    private val OPENVPN_DIRECTIVE_REGEX = Regex(
        "(?im)^\\s*(client|dev\\s+(tun|tap)\\d*|proto\\s+(udp|tcp)(4|6)?(-client)?|remote\\s+\\S+\\s+\\d+|auth-user-pass\\b|resolv-retry\\b|nobind\\b|persist-key\\b|persist-tun\\b|remote-cert-tls\\b|tls-auth\\b|tls-crypt\\b|key-direction\\b|comp-lzo\\b|verb\\s+\\d+)",
    )
    private val OPENVPN_INLINE_REGEX = Regex("(?i)<(ca|cert|key|tls-auth|tls-crypt)>")
    private val URL_ENCODED_SCHEME_REGEX = Regex(
        "(?:vless|vmess|trojan|ss|hy2|hysteria2)%3A%2F%2F",
        RegexOption.IGNORE_CASE,
    )

    fun detect(raw: String, fileNameHint: String? = null): ImportDetection {
        val text = raw.replace("\uFEFF", "").trim()
        if (text.isEmpty()) return ImportDetection(ImportKind.UNKNOWN)
        val hint = fileNameHint?.trim()?.lowercase().orEmpty()

        // Recognized-but-unsupported VPN profiles first: their bodies can
        // contain hostnames/URLs that must not be mistaken for subscriptions.
        if (isWireGuardConf(text, hint)) {
            return ImportDetection(ImportKind.WIREGUARD_CONF, unsupportedReason = WIREGUARD_REASON)
        }
        if (isOpenVpnProfile(text, hint)) {
            return ImportDetection(ImportKind.OPENVPN_PROFILE, unsupportedReason = OPENVPN_REASON)
        }

        // JSON family: SIP008 has its own shape, everything else goes
        // through SubParser's Xray/sing-box extraction.
        if (text.startsWith("{") || text.startsWith("[")) {
            val sip008 = extractSip008(text)
            if (sip008 != null) {
                return ImportDetection(ImportKind.SIP008, configLines = sip008)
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
            decoded.startsWith("{") || decoded.startsWith("[")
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

    /**
     * SIP008: `{"version":1,"servers":[{"server","server_port","method",
     * "password","remarks"?,"plugin"?,"plugin_opts"?}]}` → ss:// share links.
     * Returns null when the JSON is not SIP008-shaped at all.
     */
    private fun extractSip008(text: String): List<String>? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val servers = root.optJSONArray("servers") ?: return null
        if (servers.length() == 0) return null
        val out = LinkedHashSet<String>()
        var sawSip008Shape = false
        for (i in 0 until servers.length()) {
            val srv = servers.optJSONObject(i) ?: continue
            val host = srv.optString("server", "").trim()
            val port = srv.optInt("server_port", 0)
            val method = srv.optString("method", "").trim()
            val password = srv.optString("password", "")
            if (host.isEmpty() || port !in 1..65535 || method.isEmpty() || password.isEmpty()) continue
            sawSip008Shape = true
            val userB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("$method:$password".toByteArray(Charsets.UTF_8))
            val formattedHost = if (":" in host && !host.startsWith("[")) "[$host]" else host
            val plugin = srv.optString("plugin", "").trim()
            val pluginOpts = srv.optString("plugin_opts", "").trim()
            val query = if (plugin.isNotEmpty()) {
                val value = if (pluginOpts.isNotEmpty()) "$plugin;$pluginOpts" else plugin
                "?plugin=${urlEncode(value)}"
            } else {
                ""
            }
            val remark = srv.optString("remarks", "").trim()
                .ifBlank { srv.optString("name", "").trim() }
            val frag = if (remark.isNotEmpty()) "#${urlEncode(remark)}" else ""
            out.add("ss://$userB64@$formattedHost:$port$query$frag")
        }
        return if (sawSip008Shape) out.toList() else null
    }

    private fun urlEncode(value: String): String = runCatching {
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
    }.getOrDefault(value)
}
