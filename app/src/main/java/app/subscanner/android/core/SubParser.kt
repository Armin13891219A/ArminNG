package app.subscanner.android.core

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder

object SubParser {

    /** Hard cap on configs extracted/deduplicated from one source. */
    const val MAX_EXTRACTED_CONFIGS = 20_000

    /** Result of [extractConfigLinesDetailed]: capped lines + truncation flag. */
    data class ExtractionResult(
        val lines: List<String>,
        val truncated: Boolean = false,
    )

    val SUPPORTED_SCHEMES = listOf(
        "vless://",
        "vmess://",
        "trojan://",
        "ss://",
        "hy2://",
        "hysteria2://",
        // mihomo-only protocols (third engine)
        "tuic://",
        "anytls://",
        "ssr://",
        "mieru://",
        "mierus://",
        "wireguard://",
        "wg://",
        "awg://",
        "socks5://",
        "socks://",
    )

    private val VALID_VMESS_CIPHERS = setOf("auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero")

    private val ZERO_WIDTH_REGEX = Regex("[\\uFEFF\\u200B-\\u200D\\u2060\\u00A0]")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val URL_ENCODED_SCHEME_REGEX = Regex("(?:vless|vmess|trojan|ss|hy2|hysteria2|tuic|anytls|ssr|mieru|mierus|wireguard|wg|awg|socks5|socks)%3A%2F%2F", RegexOption.IGNORE_CASE)
    private val HTTP_URL_REGEX = Regex("https?://[^\\s<>\"'`\\)\\]]+", RegexOption.IGNORE_CASE)
    private val HY2_PORT_HOP_REGEX = Regex(
        "^((?:hy2|hysteria2)://(?:[^@/?#]+@)?(?:\\[[^\\]]+\\]|[^:/?#]+)):(\\d+-\\d+(?:,\\d+(?:-\\d+)?)*)([/?#]|$)",
        RegexOption.IGNORE_CASE,
    )

    fun safeBase64Decode(raw: String): String {
        val cleaned = raw
            .replace(ZERO_WIDTH_REGEX, "")
            .replace(WHITESPACE_REGEX, "")
            .replace("-", "+")
            .replace("_", "/")
            .trim()
        if (cleaned.isEmpty()) return ""
        val body = cleaned.trimEnd('=')
        if (body.isEmpty()) return ""
        val pad = body.length % 4
        val padded = if (pad != 0) body + "=".repeat(4 - pad) else body
        return runCatching {
            String(Base64Compat.decode(padded), Charsets.UTF_8)
        }.recoverCatching {
            String(Base64Compat.decodeLenient(cleaned), Charsets.UTF_8)
        }.getOrDefault("")
    }

    /**
     * Normalizes a certificate SHA-256 pin (`pcs` / `pinSHA256` /
     * Clash `fingerprint`) to lowercase hex. Panels emit it as plain
     * hex, colon-separated hex, or Base64 (sing-box style); Xray
     * tolerates the forms, but mihomo's `fingerprint` is hex-only and
     * a Base64 pin makes every dial die with
     * "encoding/hex: invalid byte". Returns "" when unusable.
     */
    fun normalizeCertPin(raw: String): String {
        val cleaned = raw.trim().replace(":", "").replace(" ", "")
        if (cleaned.isEmpty()) return ""
        if (cleaned.length == 64 && cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return cleaned.lowercase()
        }
        val bytes = runCatching { Base64Compat.decode(cleaned) }.getOrNull()
        if (bytes != null && bytes.size == 32) {
            return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }
        return ""
    }

    /**
     * Normalizes a REALITY public key to unpadded base64url. Panels
     * occasionally emit standard base64 (with `+`/`/`/`=` padding) or
     * hex; Xray tolerates those, but mihomo rejects the whole config
     * ("invalid REALITY public key") — one such node would kill the
     * core and every other node in a scanner batch with it. Returns
     * the input trimmed when it cannot be recognized as a 32-byte key
     * (builder-side validation then refuses it for mihomo only).
     */
    fun normalizeRealityKey(raw: String): String {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return ""
        if (cleaned.length == 64 &&
            cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        ) {
            val bytes = ByteArray(32) { i ->
                cleaned.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return Base64Compat.encodeUrlNoPad(bytes)
        }
        val bytes = runCatching {
            Base64Compat.decode(cleaned.replace('-', '+').replace('_', '/'))
        }.getOrNull()
        if (bytes != null && bytes.size == 32) {
            return Base64Compat.encodeUrlNoPad(bytes)
        }
        return cleaned
    }

    /** True when [pbk] is a decodable 32-byte REALITY public key. */
    fun isValidRealityKey(pbk: String): Boolean {
        val n = normalizeRealityKey(pbk)
        if (n.length != 43) return false
        val bytes = runCatching {
            Base64Compat.decode(n.replace('-', '+').replace('_', '/'))
        }.getOrNull()
        return bytes != null && bytes.size == 32
    }

    /** True when [sid] is a usable REALITY short id (even hex, <= 8 bytes). */
    fun isValidShortId(sid: String): Boolean {
        val s = sid.trim().lowercase().removePrefix("0x")
        return s.isEmpty() || (s.length <= 16 && s.length % 2 == 0 &&
            s.all { it in '0'..'9' || it in 'a'..'f' })
    }

    private val INLINE_CONFIG_REGEX = Regex(
        "(?:vless|vmess|trojan|ss|hy2|hysteria2)://[^\\s<>\"'`\\)\\]]+",
        RegexOption.IGNORE_CASE,
    )
    private val SUB_URL_REGEX = Regex(
        "https://raw\\.githubusercontent\\.com/[^\\s<>\"'`\\)\\]]+",
        RegexOption.IGNORE_CASE,
    )

    private fun hasSupportedScheme(text: String): Boolean =
        SUPPORTED_SCHEMES.any { text.contains(it, ignoreCase = true) }

    /** Accumulates extracted configs up to [MAX_EXTRACTED_CONFIGS]. */
    private class ConfigCollector {
        val lines = LinkedHashSet<String>()
        var truncated = false
            private set
        val isFull: Boolean get() = lines.size >= MAX_EXTRACTED_CONFIGS

        fun add(line: String) {
            if (line in lines) return
            if (isFull) {
                truncated = true
                return
            }
            lines.add(line)
        }

        fun markTruncated() {
            truncated = true
        }

        fun addAll(items: Iterable<String>) {
            for (item in items) {
                add(item)
                if (truncated) return
            }
        }
    }

    private fun extractLinesFromPlain(text: String, out: ConfigCollector) {
        for (rawLine in text.lineSequence()) {
            if (out.isFull) {
                if (hasSupportedScheme(rawLine)) {
                    out.markTruncated()
                    break
                }
                continue
            }
            val line = rawLine.replace(ZERO_WIDTH_REGEX, "").trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
            val matches = INLINE_CONFIG_REGEX.findAll(line).toList()
            when {
                matches.size >= 2 -> {
                    matches.forEach { m ->
                        val token = m.value.trimEnd('.', ',', ';')
                        if (token.length > 10) out.add(token)
                    }
                }
                SUPPORTED_SCHEMES.any { line.startsWith(it, ignoreCase = true) } -> {
                    out.add(line)
                }
                matches.size == 1 -> {
                    val token = matches.first().value.trimEnd('.', ',', ';')
                    if (token.length > 10) out.add(token)
                }
            }
        }
    }

    /** Extracts HTTP(S) subscription URLs from raw clipboard text (supports multi-line paste). */
    fun extractSubscriptionUrls(rawText: String): List<String> {
        val cleaned = rawText.replace(ZERO_WIDTH_REGEX, "").trim()
        if (cleaned.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        HTTP_URL_REGEX.findAll(cleaned).forEach { m ->
            val u = m.value.trimEnd('.', ',', ';')
            if (u.length > 10 && !isBlockedSubscriptionUrl(u)) {
                out.add(u)
            }
        }
        return out.toList()
    }

    fun extractConfigLines(rawContent: String): List<String> =
        extractConfigLinesDetailed(rawContent).lines

    /**
     * Extracts share links from any supported subscription body, merging
     * every format present instead of returning the first one that matches:
     * plain links, URL-encoded links, whole-body/per-line Base64 (decoded
     * recursively, depth-limited), Xray/sing-box JSON, SIP008 and Clash YAML.
     */
    fun extractConfigLinesDetailed(rawContent: String): ExtractionResult {
        val collector = ConfigCollector()
        try {
            collectConfigs(rawContent.replace(ZERO_WIDTH_REGEX, ""), depth = 0, out = collector)
        } catch (_: StackOverflowError) {
            // Deeply nested JSON/Base64 in a hostile body: keep what we collected.
        } catch (_: Throwable) {
            // Parse boundary: malformed bodies yield what we have, never throw.
        }
        return ExtractionResult(collector.lines.toList(), collector.truncated)
    }

    private const val MAX_EXTRACT_DEPTH = 3
    private val BASE64_BODY_REGEX = Regex("^[A-Za-z0-9+/=_-]+$")

    private fun collectConfigs(rawText: String, depth: Int, out: ConfigCollector) {
        if (depth > MAX_EXTRACT_DEPTH || out.isFull) return
        val text = rawText.trim()
        if (text.isEmpty()) return

        if (hasSupportedScheme(text)) {
            extractLinesFromPlain(text, out)
        }

        val structuredStart = text.indexOfFirst { !it.isWhitespace() }
        val firstChar = if (structuredStart >= 0) text[structuredStart] else ' '
        if (firstChar == '{' || firstChar == '[') {
            extractFromSip008(text, out)
            extractFromJsonConfig(text, out)
        }
        if (text.contains("proxies:", ignoreCase = true)) {
            extractFromClashYaml(text, out)
        }
        if (text.contains("[Interface]", ignoreCase = true) &&
            text.contains("[Peer]", ignoreCase = true)
        ) {
            parseWireGuardConfToUri(text)?.let(out::add)
        }
        if (out.isFull) return

        if (URL_ENCODED_SCHEME_REGEX.containsMatchIn(text)) {
            val decoded = urlDecode(text)
            if (decoded != text) collectConfigs(decoded, depth + 1, out)
            if (out.isFull) return
        }

        val nonCommentLines = text.lineSequence()
            .map { it.trim() }
            .filter {
                it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") &&
                    !it.startsWith("REM ", ignoreCase = true)
            }
            .toList()

        val joined = nonCommentLines.joinToString("")
        if (joined.length >= 24 && BASE64_BODY_REGEX.matches(joined)) {
            val decoded = safeBase64Decode(joined).replace(ZERO_WIDTH_REGEX, "").trim()
            if (decoded.isNotEmpty() && decoded != text && looksLikeConfigBody(decoded)) {
                collectConfigs(decoded, depth + 1, out)
                if (out.isFull) return
            }
        }

        for (line in nonCommentLines) {
            if (out.isFull) return
            if (line.length < 40 || line.contains("://")) continue
            if (!BASE64_BODY_REGEX.matches(line)) continue
            val decoded = safeBase64Decode(line).replace(ZERO_WIDTH_REGEX, "").trim()
            if (decoded.isNotEmpty() && decoded != line && looksLikeConfigBody(decoded)) {
                collectConfigs(decoded, depth + 1, out)
            }
        }
    }

    private fun looksLikeConfigBody(text: String): Boolean {
        if (hasSupportedScheme(text)) return true
        val t = text.trimStart()
        if (t.startsWith("{") || t.startsWith("[") ||
            text.contains("proxies:", ignoreCase = true) ||
            URL_ENCODED_SCHEME_REGEX.containsMatchIn(text)
        ) return true
        val compact = text.filterNot { it.isWhitespace() }
        return compact.length >= 24 && BASE64_BODY_REGEX.matches(compact)
    }

    fun extractSip008Lines(raw: String): List<String> {
        val collector = ConfigCollector()
        val shaped = extractFromSip008(raw.trim(), collector)
        return if (shaped) collector.lines.toList() else emptyList()
    }

    fun isSip008Body(raw: String): Boolean =
        extractFromSip008(raw.trim(), ConfigCollector())

    private fun extractFromSip008(text: String, out: ConfigCollector): Boolean {
        val root = try {
            JSONObject(text)
        } catch (_: Throwable) {
            return false
        }
        val servers = root.optJSONArray("servers") ?: return false
        if (servers.length() == 0) return false
        var sawSip008Shape = false
        for (i in 0 until servers.length()) {
            if (out.isFull) break
            val srv = servers.optJSONObject(i) ?: continue
            val host = srv.optString("server", "").trim()
            val port = srv.optInt("server_port", 0)
            val method = srv.optString("method", "").trim()
            val password = srv.optString("password", "")
            if (host.isEmpty() || port !in 1..65535 || method.isEmpty() || password.isEmpty()) continue
            sawSip008Shape = true
            val userB64 = Base64Compat.encodeUrlNoPad("$method:$password".toByteArray(Charsets.UTF_8))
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
        return sawSip008Shape
    }

    private fun urlEncode(value: String): String = runCatching {
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
    }.getOrDefault(value)

    private fun extractFromJsonConfig(raw: String, out: ConfigCollector) {
        try {
            val objects = ArrayList<JSONObject>()
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) {
                val arr = org.json.JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    if (out.isFull) break
                    val obj = arr.optJSONObject(i)
                    if (obj != null) {
                        objects.add(obj)
                    } else {
                        val str = arr.optString(i, "").trim()
                        if (SUPPORTED_SCHEMES.any { str.startsWith(it, ignoreCase = true) }) {
                            out.add(str)
                        }
                    }
                }
            } else {
                objects.add(JSONObject(trimmed))
            }
            for (root in objects) {
                if (out.isFull) break
                val defaultRemark = root.optString("remarks", "")
                    .ifBlank { root.optString("ps", "") }
                    .ifBlank { root.optString("name", "") }
                    .trim()
                val outbounds = root.optJSONArray("outbounds")
                if (outbounds != null) {
                    for (i in 0 until outbounds.length()) {
                        if (out.isFull) break
                        val ob = outbounds.optJSONObject(i) ?: continue
                        jsonOutboundToUri(ob, defaultRemark)?.let(out::add)
                    }
                } else {
                    jsonOutboundToUri(root, defaultRemark)?.let(out::add)
                }
            }
        } catch (_: Throwable) {
            // Includes StackOverflowError from deeply nested JSON.
        }
    }

    private val GENERIC_OUTBOUND_TAGS = setOf(
        "proxy", "direct", "block", "blocked", "dns-out", "dns", "freedom",
        "blackhole", "selector", "urltest", "out", "outbound",
    )

    private fun jsonOutboundToUri(ob: JSONObject, fallbackRemark: String): String? {
        val proto = ob.optString("protocol", ob.optString("type", "")).trim().lowercase()
        val tag = ob.optString("tag", "").trim()
        val remark = listOf(
            ob.optString("remarks", ""),
            ob.optString("ps", ""),
            ob.optString("name", ""),
            tag.takeUnless { it.lowercase() in GENERIC_OUTBOUND_TAGS }.orEmpty(),
            fallbackRemark,
        ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val frag = if (remark.isNotEmpty()) "#${urlEncode(remark)}" else ""

        // Sing-box flat format
        if (ob.has("server") && (ob.has("server_port") || proto == "hysteria2" || proto == "hy2")) {
            val host = ob.optString("server", "").trim()
            val port = ob.optInt("server_port", 0).takeIf { it in 1..65535 }
                ?: if (proto == "hysteria2" || proto == "hy2") 443 else 0
            if (host.isEmpty() || port !in 1..65535) return null
            val formattedHost = if (":" in host && !host.startsWith("[")) "[$host]" else host
            val tlsObj = ob.optJSONObject("tls")
            val tlsEnabled = if (proto == "trojan") {
                tlsObj?.optBoolean("enabled", true) ?: true
            } else {
                tlsObj?.optBoolean("enabled", false) == true
            }
            val sni = tlsObj?.optString("server_name", "")?.trim().orEmpty()
            val reality = tlsObj?.optJSONObject("reality")
            val pbk = reality?.optString("public_key", "")?.trim().orEmpty()
            val sid = reality?.optString("short_id", "")?.trim().orEmpty()
            val utlsFp = tlsObj?.optJSONObject("utls")?.optString("fingerprint", "")?.trim().orEmpty()
            val transport = ob.optJSONObject("transport")
            val net = transport?.optString("type", "tcp")?.trim()?.lowercase().orEmpty().ifEmpty { "tcp" }
            val path = transport?.optString("path", "/")?.trim().orEmpty().ifEmpty { "/" }
            val wsHost = transport?.optJSONObject("headers")?.optString("Host", "")?.trim().orEmpty()
            val serviceName = transport?.optString("service_name", "")?.trim().orEmpty()

            return when (proto) {
                "vless" -> {
                    val uuid = ob.optString("uuid", "").trim()
                    if (uuid.isEmpty()) return null
                    val flow = ob.optString("flow", "").trim()
                    val sec = when {
                        reality?.optBoolean("enabled", false) == true && pbk.isNotEmpty() -> "reality"
                        tlsEnabled -> "tls"
                        else -> "none"
                    }
                    val qp = buildList {
                        add("encryption=none")
                        add("type=${urlEncode(net)}")
                        add("security=$sec")
                        if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                        if (utlsFp.isNotEmpty()) add("fp=${urlEncode(utlsFp)}")
                        if (pbk.isNotEmpty()) add("pbk=${urlEncode(pbk)}")
                        if (sid.isNotEmpty()) add("sid=${urlEncode(sid)}")
                        if (flow.isNotEmpty()) add("flow=${urlEncode(flow)}")
                        if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                        if (net == "ws" || net == "xhttp" || net == "httpupgrade") add("path=${urlEncode(path)}")
                        if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
                    }.joinToString("&")
                    "vless://$uuid@$formattedHost:$port?$qp$frag"
                }
                "vmess" -> {
                    val uuid = ob.optString("uuid", "").trim()
                    if (uuid.isEmpty()) return null
                    val j = JSONObject()
                        .put("v", "2")
                        .put("ps", remark)
                        .put("add", host)
                        .put("port", port.toString())
                        .put("id", uuid)
                        .put("aid", ob.optInt("alter_id", 0).toString())
                        .put("scy", ob.optString("security", "auto"))
                        .put("net", net)
                        .put("host", wsHost)
                        .put("path", if (net == "grpc") serviceName else path)
                        .put("tls", if (tlsEnabled) "tls" else "")
                        .put("sni", sni)
                        .put("fp", utlsFp)
                    "vmess://${Base64Compat.encode(j.toString().toByteArray(Charsets.UTF_8))}"
                }
                "trojan" -> {
                    val pw = ob.optString("password", "").trim()
                    if (pw.isEmpty()) return null
                    val qp = buildList {
                        add("type=${urlEncode(net)}")
                        add("security=${if (tlsEnabled) "tls" else "none"}")
                        if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                        if (utlsFp.isNotEmpty()) add("fp=${urlEncode(utlsFp)}")
                        if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                        if (net == "ws" || net == "xhttp" || net == "httpupgrade") add("path=${urlEncode(path)}")
                        if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
                    }.joinToString("&")
                    "trojan://${urlEncode(pw)}@$formattedHost:$port?$qp$frag"
                }
                "shadowsocks" -> {
                    val method = ob.optString("method", "").trim()
                    val pw = ob.optString("password", "").trim()
                    if (method.isEmpty() || pw.isEmpty()) return null
                    val userB64 = Base64Compat.encodeUrlNoPad("$method:$pw".toByteArray(Charsets.UTF_8))
                    "ss://$userB64@$formattedHost:$port$frag"
                }
                "hysteria2", "hy2" -> {
                    val pw = ob.optString("password", "").trim()
                    if (pw.isEmpty()) return null
                    val obfsObj = ob.optJSONObject("obfs")
                    val obfsType = obfsObj?.optString("type", "")?.trim().orEmpty()
                    val obfsPw = obfsObj?.optString("password", "")?.trim().orEmpty()
                    val qp = buildList {
                        if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                        if (obfsType.isNotEmpty()) add("obfs=${urlEncode(obfsType)}")
                        if (obfsPw.isNotEmpty()) add("obfs-password=${urlEncode(obfsPw)}")
                    }.joinToString("&")
                    val qStr = if (qp.isNotEmpty()) "?$qp" else ""
                    "hy2://${urlEncode(pw)}@$formattedHost:$port$qStr$frag"
                }
                else -> null
            }
        }

        // Xray JSON outbound format
        val settings = ob.optJSONObject("settings") ?: return null
        val stream = ob.optJSONObject("streamSettings")
        val net = stream?.optString("network", "tcp")?.trim()?.lowercase()?.let { if (it == "raw") "tcp" else it } ?: "tcp"
        val secRaw = stream?.optString("security", "")?.trim()?.lowercase().orEmpty()
        val sec = secRaw.ifEmpty { if (proto == "trojan") "tls" else "none" }
        val tls = stream?.optJSONObject("tlsSettings")
        val reality = stream?.optJSONObject("realitySettings")
        val sni = reality?.optString("serverName", "")?.takeIf { it.isNotEmpty() }
            ?: tls?.optString("serverName", "")?.takeIf { it.isNotEmpty() } ?: ""
        val fp = reality?.optString("fingerprint", "")?.takeIf { it.isNotEmpty() }
            ?: tls?.optString("fingerprint", "")?.takeIf { it.isNotEmpty() } ?: ""
        val pbk = reality?.optString("publicKey", "") ?: ""
        val sid = reality?.optString("shortId", "") ?: ""
        val spx = reality?.optString("spiderX", "") ?: ""
        val ws = stream?.optJSONObject("wsSettings")
        val xhttp = stream?.optJSONObject("xhttpSettings")
        val hu = stream?.optJSONObject("httpupgradeSettings")
        val grpc = stream?.optJSONObject("grpcSettings")
        val wsHost = ws?.optString("host", "")?.ifEmpty { ws.optJSONObject("headers")?.optString("Host", "").orEmpty() }
            ?: xhttp?.optString("host", "")
            ?: hu?.optString("host", "") ?: ""
        val path = ws?.optString("path", "/")
            ?: xhttp?.optString("path", "/")
            ?: hu?.optString("path", "/") ?: "/"
        val serviceName = grpc?.optString("serviceName", "") ?: ""
        val grpcMode = if (grpc?.optBoolean("multiMode", false) == true) "multi" else ""

        return when (proto) {
            "vless" -> {
                val vnext = settings.optJSONArray("vnext")?.optJSONObject(0)
                val host = vnext?.optString("address", "")?.ifEmpty { settings.optString("address", "") } ?: settings.optString("address", "")
                val port = vnext?.optInt("port", 0)?.takeIf { it > 0 } ?: settings.optInt("port", 0)
                val user = vnext?.optJSONArray("users")?.optJSONObject(0)
                val uuid = user?.optString("id", "")?.ifEmpty { settings.optString("id", "") } ?: settings.optString("id", "")
                val flow = user?.optString("flow", "")?.ifEmpty { settings.optString("flow", "") } ?: settings.optString("flow", "")
                if (host.isEmpty() || uuid.isEmpty() || port !in 1..65535) return null
                val fh = if (":" in host && !host.startsWith("[")) "[$host]" else host
                val qp = buildList {
                    add("encryption=none")
                    add("type=${urlEncode(net)}")
                    add("security=$sec")
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (fp.isNotEmpty()) add("fp=${urlEncode(fp)}")
                    if (pbk.isNotEmpty()) add("pbk=${urlEncode(pbk)}")
                    if (sid.isNotEmpty()) add("sid=${urlEncode(sid)}")
                    if (spx.isNotEmpty()) add("spx=${urlEncode(spx)}")
                    if (flow.isNotEmpty()) add("flow=${urlEncode(flow)}")
                    if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                    if (net in setOf("ws", "xhttp", "httpupgrade")) add("path=${urlEncode(path)}")
                    if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
                    if (grpcMode.isNotEmpty()) add("mode=$grpcMode")
                }.joinToString("&")
                "vless://$uuid@$fh:$port?$qp$frag"
            }
            "vmess" -> {
                val vnext = settings.optJSONArray("vnext")?.optJSONObject(0)
                val host = vnext?.optString("address", "")?.ifEmpty { settings.optString("address", "") } ?: settings.optString("address", "")
                val port = vnext?.optInt("port", 0)?.takeIf { it > 0 } ?: settings.optInt("port", 0)
                val user = vnext?.optJSONArray("users")?.optJSONObject(0)
                val uuid = user?.optString("id", "")?.ifEmpty { settings.optString("id", "") } ?: settings.optString("id", "")
                if (host.isEmpty() || uuid.isEmpty() || port !in 1..65535) return null
                val j = JSONObject()
                    .put("v", "2")
                    .put("ps", remark)
                    .put("add", host)
                    .put("port", port.toString())
                    .put("id", uuid)
                    .put("aid", (user?.optInt("alterId", 0) ?: 0).toString())
                    .put("scy", user?.optString("security", "auto") ?: "auto")
                    .put("net", net)
                    .put("host", wsHost)
                    .put("path", if (net == "grpc") serviceName else path)
                    .put("tls", if (sec == "tls") "tls" else "")
                    .put("sni", sni)
                    .put("fp", fp)
                "vmess://${Base64Compat.encode(j.toString().toByteArray(Charsets.UTF_8))}"
            }
            "trojan" -> {
                val srv = settings.optJSONArray("servers")?.optJSONObject(0)
                val host = srv?.optString("address", "")?.ifEmpty { settings.optString("address", "") } ?: settings.optString("address", "")
                val port = srv?.optInt("port", 0)?.takeIf { it > 0 } ?: settings.optInt("port", 0)
                val pw = srv?.optString("password", "")?.ifEmpty { settings.optString("password", "") } ?: settings.optString("password", "")
                if (host.isEmpty() || pw.isEmpty() || port !in 1..65535) return null
                val fh = if (":" in host && !host.startsWith("[")) "[$host]" else host
                val qp = buildList {
                    add("type=${urlEncode(net)}")
                    add("security=$sec")
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (fp.isNotEmpty()) add("fp=${urlEncode(fp)}")
                    if (pbk.isNotEmpty()) add("pbk=${urlEncode(pbk)}")
                    if (sid.isNotEmpty()) add("sid=${urlEncode(sid)}")
                    if (spx.isNotEmpty()) add("spx=${urlEncode(spx)}")
                    if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                    if (net in setOf("ws", "xhttp", "httpupgrade")) add("path=${urlEncode(path)}")
                    if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
                    if (grpcMode.isNotEmpty()) add("mode=$grpcMode")
                }.joinToString("&")
                "trojan://${urlEncode(pw)}@$fh:$port?$qp$frag"
            }
            "shadowsocks" -> {
                val srv = settings.optJSONArray("servers")?.optJSONObject(0)
                val host = srv?.optString("address", "")?.ifEmpty { settings.optString("address", "") } ?: settings.optString("address", "")
                val port = srv?.optInt("port", 0)?.takeIf { it > 0 } ?: settings.optInt("port", 0)
                val method = srv?.optString("method", "")?.ifEmpty { settings.optString("method", "") } ?: settings.optString("method", "")
                val pw = srv?.optString("password", "")?.ifEmpty { settings.optString("password", "") } ?: settings.optString("password", "")
                if (host.isEmpty() || method.isEmpty() || pw.isEmpty() || port !in 1..65535) return null
                val fh = if (":" in host && !host.startsWith("[")) "[$host]" else host
                val userB64 = Base64Compat.encodeUrlNoPad("$method:$pw".toByteArray(Charsets.UTF_8))
                "ss://$userB64@$fh:$port$frag"
            }
            else -> null
        }
    }

    // ========================================================================
    // CLASH YAML PARSER (NESTED FLOW MAPS/ARRAYS + ARBITRARY BLOCK INDENTATION)
    // ========================================================================
    private fun parseInlineYamlArray(str: String): List<Any> {
        val inner = str.trim().removePrefix("[").removeSuffix("]")
        val items = ArrayList<Any>()
        val cur = StringBuilder()
        var quote: Char? = null
        var depth = 0
        for (i in inner.indices) {
            val ch = inner[i]
            if (quote != null) {
                if (ch == quote && (i == 0 || inner[i - 1] != '\\')) quote = null
                cur.append(ch)
                continue
            }
            if (ch == '"' || ch == '\'') {
                quote = ch
                cur.append(ch)
                continue
            }
            if (ch == '{' || ch == '[') depth++
            if (ch == '}' || ch == ']') depth = (depth - 1).coerceAtLeast(0)
            if (depth == 0 && ch == ',') {
                if (cur.isNotBlank()) items.add(cleanYamlValue(cur.toString()))
                cur.clear()
                continue
            }
            cur.append(ch)
        }
        if (cur.isNotBlank()) items.add(cleanYamlValue(cur.toString()))
        return items
    }

    private fun parseInlineYamlObject(str: String): MutableMap<String, Any> {
        val inner = str.trim().removePrefix("{").removeSuffix("}")
        val obj = LinkedHashMap<String, Any>()
        val key = StringBuilder()
        val valBuf = StringBuilder()
        var inKey = true
        var quote: Char? = null
        var depth = 0

        fun commit() {
            val k = key.toString().trim().trim('"', '\'').lowercase()
            if (k.isNotEmpty()) {
                obj[k] = cleanYamlValue(valBuf.toString())
            }
            key.clear()
            valBuf.clear()
            inKey = true
        }

        for (i in inner.indices) {
            val ch = inner[i]
            if (quote != null) {
                if (ch == quote && (i == 0 || inner[i - 1] != '\\')) quote = null
                if (inKey) key.append(ch) else valBuf.append(ch)
                continue
            }
            if (ch == '"' || ch == '\'') {
                quote = ch
                if (inKey) key.append(ch) else valBuf.append(ch)
                continue
            }
            if (ch == '{' || ch == '[') depth++
            if (ch == '}' || ch == ']') depth = (depth - 1).coerceAtLeast(0)
            if (depth == 0 && ch == ':' && inKey) {
                inKey = false
                continue
            }
            if (depth == 0 && ch == ',') {
                commit()
                continue
            }
            if (inKey) key.append(ch) else valBuf.append(ch)
        }
        commit()
        return obj
    }

    private fun cleanYamlValue(raw: String): Any {
        var v = raw.trim()
        if (v.isEmpty()) return ""
        if (v.startsWith("{") && v.endsWith("}")) return parseInlineYamlObject(v)
        if (v.startsWith("[") && v.endsWith("]")) return parseInlineYamlArray(v)
        if ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'"))) {
            return v.substring(1, v.length - 1)
        }
        val commentIdx = v.indexOf(" #")
        if (commentIdx >= 0) v = v.substring(0, commentIdx).trim()
        return v
    }

    private data class YamlFrame(
        val indent: Int,
        val map: MutableMap<String, Any>,
        var lastKey: String? = null,
    )

    private fun extractFromClashYaml(yaml: String, out: ConfigCollector) {
        var inProxies = false
        var itemIndent = -1
        var current: MutableMap<String, Any>? = null
        val stack = ArrayList<YamlFrame>()

        fun flushCurrent() {
            val cur = current ?: return
            clashAnyMapToUri(cur)?.let(out::add)
            current = null
            stack.clear()
        }

        for (rawLine in yaml.lineSequence()) {
            if (out.isFull) break
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (!inProxies) {
                if (trimmed.startsWith("proxies:", ignoreCase = true)) {
                    inProxies = true
                    itemIndent = -1
                }
                continue
            }
            val indent = rawLine.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            if (indent == 0 && !trimmed.startsWith("-")) {
                flushCurrent()
                break
            }
            if (trimmed.startsWith("-") && trimmed.removePrefix("-").trim().startsWith("{") && trimmed.endsWith("}")) {
                flushCurrent()
                val body = trimmed.substring(trimmed.indexOf('{'))
                clashAnyMapToUri(parseInlineYamlObject(body))?.let(out::add)
                continue
            }
            if (trimmed.startsWith("- ")) {
                val isNewProxy = itemIndent == -1 || indent <= itemIndent
                if (isNewProxy) {
                    flushCurrent()
                    itemIndent = indent
                    val map = LinkedHashMap<String, Any>()
                    current = map
                    val frame = YamlFrame(indent = indent + 2, map = map)
                    stack.add(frame)
                    val rest = trimmed.removePrefix("- ").trim()
                    val idx = rest.indexOf(":")
                    if (idx > 0) {
                        val k = rest.substring(0, idx).trim().trim('"', '\'').lowercase()
                        val vRaw = rest.substring(idx + 1).trim()
                        map[k] = if (vRaw.isEmpty()) LinkedHashMap<String, Any>() else cleanYamlValue(vRaw)
                        frame.lastKey = k
                    }
                    continue
                }
                if (current != null && stack.isNotEmpty()) {
                    while (stack.size > 1 && indent < stack.last().indent) stack.removeAt(stack.lastIndex)
                    val top = stack.last()
                    val lk = top.lastKey
                    if (lk != null) {
                        @Suppress("UNCHECKED_CAST")
                        val list = (top.map[lk] as? MutableList<Any>) ?: ArrayList<Any>().also { top.map[lk] = it }
                        list.add(cleanYamlValue(trimmed.removePrefix("- ").trim()))
                    }
                }
                continue
            }
            if (current != null && stack.isNotEmpty()) {
                val idx = trimmed.indexOf(":")
                if (idx <= 0) continue
                val k = trimmed.substring(0, idx).trim().trim('"', '\'').lowercase()
                val vRaw = trimmed.substring(idx + 1).trim()

                while (stack.size > 1 && indent < stack.last().indent) stack.removeAt(stack.lastIndex)
                var target = stack.last()
                val lk = target.lastKey
                @Suppress("UNCHECKED_CAST")
                if (indent > target.indent && lk != null && target.map[lk] is MutableMap<*, *>) {
                    val nested = YamlFrame(indent = indent, map = target.map[lk] as MutableMap<String, Any>)
                    stack.add(nested)
                    target = nested
                }
                target.map[k] = if (vRaw.isEmpty()) LinkedHashMap<String, Any>() else cleanYamlValue(vRaw)
                target.lastKey = k
            }
        }
        flushCurrent()
    }

    @Suppress("UNCHECKED_CAST")
    private fun clashAnyMapToUri(m: Map<String, Any>): String? {
        fun str(map: Map<String, Any>?, vararg keys: String): String {
            if (map == null) return ""
            for (k in keys) {
                val v = map[k]
                if (v is String && v.isNotBlank()) return v.trim()
                if (v is Number || v is Boolean) return v.toString()
            }
            return ""
        }
        fun subMap(map: Map<String, Any>?, key: String): Map<String, Any>? = map?.get(key) as? Map<String, Any>
        fun strList(map: Map<String, Any>?, key: String): List<String> {
            val v = map?.get(key) ?: return emptyList()
            return when (v) {
                is List<*> -> v.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                is String -> v.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                else -> emptyList()
            }
        }

        val type = str(m, "type").lowercase()
        val host = str(m, "server")
        val port = str(m, "port").toIntOrNull()?.takeIf { it in 1..65535 }
            ?: if (type == "hysteria2" || type == "hy2") 443 else return null
        if (type.isEmpty() || host.isEmpty()) return null

        val name = str(m, "name")
        val frag = if (name.isNotEmpty()) "#${urlEncode(name)}" else ""
        val fh = if (":" in host && !host.startsWith("[")) "[$host]" else host
        val net = str(m, "network").lowercase().ifEmpty { "tcp" }
        val tlsRaw = str(m, "tls")
        val tls = when {
            tlsRaw.equals("true", ignoreCase = true) -> true
            tlsRaw.equals("false", ignoreCase = true) -> false
            else -> type == "trojan"
        }
        val sni = str(m, "servername", "sni")
        val fp = str(m, "client-fingerprint", "fp")
        val alpn = strList(m, "alpn").joinToString(",")
        val pcs = str(m, "fingerprint")
        // Fake-SNI cert-verify name (mihomo name-cert-verify == link vcn);
        // dropping it breaks such nodes on mihomo with an x509 name error.
        val vcn = str(m, "name-cert-verify")
        val skipCertVerify = str(m, "skip-cert-verify").equals("true", ignoreCase = true)

        val wsOpts = subMap(m, "ws-opts")
        val wsHeaders = subMap(wsOpts, "headers")
        val grpcOpts = subMap(m, "grpc-opts")
        val realityOpts = subMap(m, "reality-opts")
        val h2Opts = subMap(m, "h2-opts")
        val httpOpts = subMap(m, "http-opts")
        val httpHeaders = subMap(httpOpts, "headers")

        val wsHost = str(wsHeaders, "host").ifEmpty {
            strList(h2Opts, "host").firstOrNull().orEmpty()
        }.ifEmpty {
            strList(httpHeaders, "host").firstOrNull().orEmpty()
        }.ifEmpty { str(m, "host") }
        val path = str(wsOpts, "path").ifEmpty {
            str(h2Opts, "path")
        }.ifEmpty {
            strList(httpOpts, "path").firstOrNull().orEmpty()
        }.ifEmpty { str(m, "path").ifEmpty { "/" } }

        val pbk = str(realityOpts, "public-key").ifEmpty { str(m, "public-key") }
        val sid = str(realityOpts, "short-id").ifEmpty { str(m, "short-id") }
        val spx = str(realityOpts, "spider-x").ifEmpty { str(m, "spider-x") }
        val serviceName = str(grpcOpts, "grpc-service-name").ifEmpty { str(m, "grpc-service-name") }
        val mode = str(m, "mode")

        return when (type) {
            "vless" -> {
                val uuid = str(m, "uuid").ifEmpty { return null }
                val sec = if (pbk.isNotEmpty()) "reality" else if (tls) "tls" else "none"
                val qp = buildList {
                    add("encryption=none")
                    add("type=${urlEncode(net)}")
                    add("security=$sec")
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (fp.isNotEmpty()) add("fp=${urlEncode(fp)}")
                    if (alpn.isNotEmpty()) add("alpn=${urlEncode(alpn)}")
                    if (pbk.isNotEmpty()) add("pbk=${urlEncode(pbk)}")
                    if (sid.isNotEmpty()) add("sid=${urlEncode(sid)}")
                    if (spx.isNotEmpty()) add("spx=${urlEncode(spx)}")
                    if (pcs.isNotEmpty()) add("pcs=${urlEncode(pcs)}")
                    if (vcn.isNotEmpty()) add("vcn=${urlEncode(vcn)}")
                    if (skipCertVerify) add("insecure=1")
                    str(m, "flow").takeIf { it.isNotEmpty() }?.let { add("flow=${urlEncode(it)}") }
                    if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                    if (net in setOf("ws", "xhttp", "httpupgrade")) add("path=${urlEncode(path)}")
                    if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
                    if (mode.isNotEmpty()) add("mode=${urlEncode(mode)}")
                }.joinToString("&")
                "vless://$uuid@$fh:$port?$qp$frag"
            }
            "vmess" -> {
                val uuid = str(m, "uuid").ifEmpty { return null }
                val j = JSONObject()
                    .put("v", "2")
                    .put("ps", name)
                    .put("add", host)
                    .put("port", port.toString())
                    .put("id", uuid)
                    .put("aid", str(m, "alterid").ifEmpty { "0" })
                    .put("scy", str(m, "cipher").ifEmpty { "auto" })
                    .put("net", net)
                    .put("host", wsHost)
                    .put("path", if (net == "grpc") serviceName else path)
                    .put("tls", if (tls) "tls" else "")
                    .put("sni", sni)
                    .put("fp", fp)
                    .put("alpn", alpn)
                "vmess://${Base64Compat.encode(j.toString().toByteArray(Charsets.UTF_8))}"
            }
            "trojan" -> {
                val pw = str(m, "password").ifEmpty { return null }
                val sec = if (pbk.isNotEmpty()) "reality" else if (tls) "tls" else "none"
                val qp = buildList {
                    add("type=${urlEncode(net)}")
                    add("security=$sec")
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (fp.isNotEmpty()) add("fp=${urlEncode(fp)}")
                    if (alpn.isNotEmpty()) add("alpn=${urlEncode(alpn)}")
                    if (pbk.isNotEmpty()) add("pbk=${urlEncode(pbk)}")
                    if (sid.isNotEmpty()) add("sid=${urlEncode(sid)}")
                    if (spx.isNotEmpty()) add("spx=${urlEncode(spx)}")
                    if (pcs.isNotEmpty()) add("pcs=${urlEncode(pcs)}")
                    if (vcn.isNotEmpty()) add("vcn=${urlEncode(vcn)}")
                    if (skipCertVerify) add("insecure=1")
                    if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                    if (net in setOf("ws", "xhttp", "httpupgrade")) add("path=${urlEncode(path)}")
                    if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
                    if (mode.isNotEmpty()) add("mode=${urlEncode(mode)}")
                }.joinToString("&")
                "trojan://${urlEncode(pw)}@$fh:$port?$qp$frag"
            }
            "ss" -> {
                val method = str(m, "cipher").ifEmpty { return null }
                val pw = str(m, "password").ifEmpty { return null }
                val userB64 = Base64Compat.encodeUrlNoPad("$method:$pw".toByteArray(Charsets.UTF_8))
                val plugin = str(m, "plugin")
                val qStr = if (plugin.isNotEmpty()) "?plugin=${urlEncode(plugin)}" else ""
                "ss://$userB64@$fh:$port$qStr$frag"
            }
            "hysteria2", "hy2" -> {
                val pw = str(m, "password").ifEmpty { return null }
                val obfs = str(m, "obfs")
                val obfsPw = str(m, "obfs-password")
                val ports = str(m, "ports")
                val qp = buildList {
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (obfs.isNotEmpty()) add("obfs=${urlEncode(obfs)}")
                    if (obfsPw.isNotEmpty()) add("obfs-password=${urlEncode(obfsPw)}")
                    if (ports.isNotEmpty()) add("mport=${urlEncode(ports)}")
                    if (pcs.isNotEmpty()) add("pinSHA256=${urlEncode(pcs)}")
                }.joinToString("&")
                val qStr = if (qp.isNotEmpty()) "?$qp" else ""
                "hy2://${urlEncode(pw)}@$fh:$port$qStr$frag"
            }
            "tuic" -> {
                val uuid = str(m, "uuid").ifEmpty { return null }
                val pw = str(m, "password").ifEmpty { return null }
                val qp = buildList {
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (alpn.isNotEmpty()) add("alpn=${urlEncode(alpn)}")
                    if (str(m, "skip-cert-verify") == "true") add("insecure=1")
                    str(m, "congestion-controller").takeIf { it.isNotEmpty() }
                        ?.let { add("congestion-controller=${urlEncode(it)}") }
                    str(m, "udp-relay-mode").takeIf { it.isNotEmpty() }
                        ?.let { add("udp-relay-mode=${urlEncode(it)}") }
                    str(m, "reduce-rtt").takeIf { it.isNotEmpty() }
                        ?.let { add("reduce-rtt=${urlEncode(it)}") }
                    str(m, "heartbeat-interval").takeIf { it.isNotEmpty() }
                        ?.let { add("heartbeat-interval=${urlEncode(it)}") }
                    str(m, "disable-sni").takeIf { it.isNotEmpty() }
                        ?.let { add("disable-sni=${urlEncode(it)}") }
                    if (pcs.isNotEmpty()) add("pcs=${urlEncode(pcs)}")
                }.joinToString("&")
                "tuic://${urlEncode(uuid)}:${urlEncode(pw)}@$fh:$port?$qp$frag"
            }
            "anytls" -> {
                val pw = str(m, "password").ifEmpty { return null }
                val qp = buildList {
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (alpn.isNotEmpty()) add("alpn=${urlEncode(alpn)}")
                    if (str(m, "skip-cert-verify") == "true") add("insecure=1")
                    str(m, "idle-session-check-interval").takeIf { it.isNotEmpty() }
                        ?.let { add("idle-session-check-interval=${urlEncode(it)}") }
                    str(m, "idle-session-timeout").takeIf { it.isNotEmpty() }
                        ?.let { add("idle-session-timeout=${urlEncode(it)}") }
                    str(m, "min-idle-session").takeIf { it.isNotEmpty() }
                        ?.let { add("min-idle-session=${urlEncode(it)}") }
                    if (pcs.isNotEmpty()) add("pcs=${urlEncode(pcs)}")
                }.joinToString("&")
                "anytls://${urlEncode(pw)}@$fh:$port?$qp$frag"
            }
            "wireguard" -> {
                val priv = str(m, "private-key").ifEmpty { return null }
                val pub = str(m, "public-key").ifEmpty { return null }
                val awgOpts = subMap(m, "amnezia-wg-option")
                val qp = buildList {
                    add("publicKey=${urlEncode(pub)}")
                    str(m, "pre-shared-key").takeIf { it.isNotEmpty() }
                        ?.let { add("presharedKey=${urlEncode(it)}") }
                    str(m, "ip").takeIf { it.isNotEmpty() }?.let { add("address=${urlEncode(it)}") }
                    str(m, "ipv6").takeIf { it.isNotEmpty() }?.let { add("ipv6=${urlEncode(it)}") }
                    val allowed = strList(m, "allowed-ips")
                    if (allowed.isNotEmpty()) add("allowedIPs=${urlEncode(allowed.joinToString(","))}")
                    val reserved = strList(m, "reserved")
                    if (reserved.isNotEmpty()) add("reserved=${urlEncode(reserved.joinToString(","))}")
                    str(m, "mtu").takeIf { it.isNotEmpty() }?.let { add("mtu=${urlEncode(it)}") }
                    str(m, "persistent-keepalive").takeIf { it.isNotEmpty() }
                        ?.let { add("persistentKeepalive=${urlEncode(it)}") }
                    for (k in listOf("jc", "jmin", "jmax", "s1", "s2", "h1", "h2", "h3", "h4")) {
                        str(awgOpts, k).takeIf { it.isNotEmpty() }?.let { add("$k=${urlEncode(it)}") }
                    }
                }.joinToString("&")
                val scheme = if (awgOpts != null) "awg" else "wireguard"
                "$scheme://${urlEncode(priv)}@$fh:$port?$qp$frag"
            }
            "ssr" -> {
                val method = str(m, "cipher").ifEmpty { return null }
                val pw = str(m, "password").ifEmpty { return null }
                val inner = buildString {
                    append("$host:$port:${str(m, "protocol").ifEmpty { "origin" }}:$method:")
                    append("${str(m, "obfs").ifEmpty { "plain" }}:")
                    append(Base64Compat.encodeUrlNoPad(pw.toByteArray(Charsets.UTF_8)))
                    append("/?")
                    val qp = buildList {
                        str(m, "obfs-param").takeIf { it.isNotEmpty() }?.let {
                            add("obfsparam=${Base64Compat.encodeUrlNoPad(it.toByteArray(Charsets.UTF_8))}")
                        }
                        str(m, "protocol-param").takeIf { it.isNotEmpty() }?.let {
                            add("protoparam=${Base64Compat.encodeUrlNoPad(it.toByteArray(Charsets.UTF_8))}")
                        }
                        if (name.isNotEmpty()) {
                            add("remarks=${Base64Compat.encodeUrlNoPad(name.toByteArray(Charsets.UTF_8))}")
                        }
                    }.joinToString("&")
                    append(qp)
                }
                "ssr://${Base64Compat.encodeUrlNoPad(inner.toByteArray(Charsets.UTF_8))}"
            }
            "mieru" -> {
                val user = str(m, "username").ifEmpty { return null }
                val pw = str(m, "password").ifEmpty { return null }
                val qp = buildList {
                    str(m, "transport").takeIf { it.isNotEmpty() }
                        ?.let { add("transport=${urlEncode(it)}") }
                    str(m, "multiplexing").takeIf { it.isNotEmpty() }
                        ?.let { add("multiplexing=${urlEncode(it)}") }
                    str(m, "port-range").takeIf { it.isNotEmpty() }
                        ?.let { add("port-range=${urlEncode(it)}") }
                }.joinToString("&")
                val qStr = if (qp.isNotEmpty()) "?$qp" else ""
                "mieru://${urlEncode(user)}:${urlEncode(pw)}@$fh:$port$qStr$frag"
            }
            "socks5", "http" -> {
                val user = str(m, "username")
                val pw = str(m, "password")
                val auth = if (user.isNotEmpty()) "${urlEncode(user)}:${urlEncode(pw)}@" else ""
                val qp = buildList {
                    if (tls) add("security=tls")
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (str(m, "skip-cert-verify") == "true") add("insecure=1")
                }.joinToString("&")
                val qStr = if (qp.isNotEmpty()) "?$qp" else ""
                "$type://$auth$fh:$port$qStr$frag"
            }
            else -> null
        }
    }

    /** Extracts raw GitHub subscription URLs referenced inside a repo README.md. */
    fun extractSubUrlsFromMarkdown(markdown: String): List<String> {
        if (markdown.isBlank()) return emptyList()
        val skipExt = listOf(".png", ".jpg", ".jpeg", ".gif", ".svg", ".webp", ".ico", ".zip", ".apk", ".exe", ".pdf", ".md", ".mp4")
        return SUB_URL_REGEX.findAll(markdown)
            .map { it.value.trimEnd('.', ',', ';') }
            .filter { url ->
                val lower = url.lowercase().substringBefore("?").substringBefore("#")
                skipExt.none { lower.endsWith(it) }
            }
            .distinct()
            .take(8)
            .toList()
    }

    fun parseConfig(rawConfig: String): NodeDetails? {
        val config = rawConfig.trim()
        return try {
            when {
                config.startsWith("vmess://", ignoreCase = true) -> parseVmess(config)
                config.startsWith("ss://", ignoreCase = true) -> parseShadowsocks(config)
                config.startsWith("ssr://", ignoreCase = true) -> parseSsr(config)
                config.startsWith("vless://", ignoreCase = true) ||
                    config.startsWith("trojan://", ignoreCase = true) ||
                    config.startsWith("hy2://", ignoreCase = true) ||
                    config.startsWith("hysteria2://", ignoreCase = true) ||
                    config.startsWith("tuic://", ignoreCase = true) ||
                    config.startsWith("anytls://", ignoreCase = true) ||
                    config.startsWith("mieru://", ignoreCase = true) ||
                    config.startsWith("mierus://", ignoreCase = true) ||
                    config.startsWith("wireguard://", ignoreCase = true) ||
                    config.startsWith("wg://", ignoreCase = true) ||
                    config.startsWith("awg://", ignoreCase = true) ||
                    config.startsWith("socks5://", ignoreCase = true) ||
                    config.startsWith("socks://", ignoreCase = true) -> parseUriScheme(config)
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseVmess(config: String): NodeDetails? {
        val payload = config.substring(8).substringBefore("#").trim()
        val decoded = safeBase64Decode(payload)
        if (decoded.isEmpty()) return null
        val json = JSONObject(decoded)
        val host = json.optString("add", "").trim()
        val port = json.optString("port", "0").trim().toIntOrNull() ?: 0
        val uuid = json.optString("id", "").trim()
        if (host.isEmpty() || uuid.isEmpty() || uuid.any { it.isWhitespace() } || port !in 1..65535) {
            return null
        }
        val netRaw = json.optString("net", "tcp").trim().lowercase().ifEmpty { "tcp" }
        val net = if (netRaw == "raw") "tcp" else netRaw
        val tlsFlag = json.optString("tls", "").trim().lowercase()
        val security = if (tlsFlag in setOf("tls", "1", "true")) "tls" else "none"
        val cipherRaw = json.optString("scy", "auto").trim().lowercase().ifEmpty { "auto" }
        val cipher = if (cipherRaw in VALID_VMESS_CIPHERS) cipherRaw else "auto"
        val hostHeader = json.optString("host", "").trim()
        val sni = json.optString("sni", "").trim().ifEmpty { hostHeader.ifEmpty { host } }
        val pathVal = json.optString("path", "/").trim().ifEmpty { "/" }

        return NodeDetails(
            protocol = "vmess",
            host = host,
            port = port,
            uuid = uuid,
            alterId = json.optString("aid", "0").trim().toIntOrNull() ?: 0,
            cipher = cipher,
            net = net,
            headerType = json.optString("type", "none").trim().lowercase().ifEmpty { "none" },
            security = security,
            sni = sni,
            hostHeader = hostHeader,
            path = pathVal,
            fp = json.optString("fp", "chrome").trim().ifEmpty { "chrome" },
            alpn = json.optString("alpn", "").trim(),
            mode = json.optString("type", "").trim().lowercase(),
            serviceName = if (net == "grpc") pathVal else "",
        )
    }

    private fun parseShadowsocks(config: String): NodeDetails? {
        val query = config.substringAfter("?", "").substringBefore("#")
        val body = config.substring(5).substringBefore("#").substringBefore("?").trim()
        val userPart: String
        val hostPort: String
        if ("@" in body) {
            val splitIdx = body.lastIndexOf("@")
            val rawUser = urlDecode(body.substring(0, splitIdx))
            hostPort = body.substring(splitIdx + 1).trimEnd('/')
            userPart = if (":" in rawUser) rawUser else safeBase64Decode(rawUser)
        } else {
            val decoded = safeBase64Decode(urlDecode(body))
            val splitIdx = decoded.lastIndexOf("@")
            if (splitIdx <= 0) return null
            userPart = decoded.substring(0, splitIdx)
            hostPort = decoded.substring(splitIdx + 1).trimEnd('/')
        }
        val colonIdx = userPart.indexOf(":")
        if (colonIdx <= 0) return null
        val method = urlDecode(userPart.substring(0, colonIdx)).trim()
        val password = urlDecode(userPart.substring(colonIdx + 1)).trim()
        if (method.isEmpty() || password.isEmpty() || method.any { it.isWhitespace() }) {
            return null
        }
        val uri = URI("ss://$hostPort")
        val host = uri.host?.trim()?.trim('[', ']') ?: return null
        val port = uri.port
        if (host.isEmpty() || port !in 1..65535) return null
        val params = parseQueryParams(query)
        val extras = LinkedHashMap<String, String>()
        params["plugin"]?.takeIf { it.isNotBlank() }?.let { rawPlugin ->
            // SIP002 plugin value is "name;k=v;k=v" in one parameter.
            val parts = rawPlugin.split(';')
            extras["plugin"] = parts.first().trim()
            if (parts.size > 1) extras["plugin-opts"] = parts.drop(1).joinToString(";")
        }
        params["plugin-opts"]?.takeIf { it.isNotBlank() }?.let { extras["plugin-opts"] = it }
        return NodeDetails(
            protocol = "shadowsocks",
            host = host,
            port = port,
            method = method,
            password = password,
            net = "tcp",
            security = "none",
            sni = host,
            extras = extras,
        )
    }

    private fun parseUriScheme(config: String): NodeDetails? {
        val schemeEnd = config.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = config.substring(0, schemeEnd).lowercase()
        val isHy2 = scheme == "hy2" || scheme == "hysteria2"
        var withoutFragment = config.substringBefore("#")
        var portHopping = ""

        if (isHy2) {
            val hop = HY2_PORT_HOP_REGEX.find(withoutFragment)
            if (hop != null) {
                portHopping = hop.groupValues[2]
                val firstPort = portHopping.split('-', ',').firstOrNull().orEmpty()
                if (firstPort.isNotEmpty()) {
                    withoutFragment = "${hop.groupValues[1]}:$firstPort${hop.groupValues[3]}${withoutFragment.substring(hop.range.last + 1)}"
                }
            }
        }

        val uri = parseRobustUri(withoutFragment) ?: return null
        val host = uri.host?.trim()?.trim('[', ']') ?: return null
        // Hysteria2 share links commonly omit the port, meaning 443.
        val port = if (uri.port == -1 && (isHy2 || scheme in setOf("tuic", "anytls"))) 443 else uri.port
        if (host.isEmpty() || port !in 1..65535) return null
        val secret = urlDecode(uri.rawUserInfo ?: "").trim()
        val authOptional = scheme in setOf("socks", "socks5")
        if (!authOptional && (secret.isEmpty() || secret.any { it.isWhitespace() })) return null
        if (secret.any { it.isWhitespace() }) return null

        // parseQueryParams already URL-decodes keys and values once (avoid double URL-decoding).
        val params = parseQueryParams(uri.rawQuery)
        fun q(key: String, default: String = ""): String = params[key]?.trim().orEmpty().ifEmpty { default }

        if (isHy2 && portHopping.isEmpty()) {
            portHopping = q("mport")
        }

        val defaultSec = if (scheme in setOf("trojan", "hy2", "hysteria2", "tuic", "anytls")) "tls" else "none"
        val netRaw = q("type", "tcp").lowercase()
        val net = if (netRaw == "raw") "tcp" else netRaw
        val path = q("path", "/").ifEmpty { "/" }

        // user:pass userinfo (TUIC uuid:password, Mieru/SOCKS user:pass);
        // single-secret schemes keep the whole userinfo as the secret.
        val userPass = secret.split(":", limit = 2)
        val hasUserPass = scheme in setOf("tuic", "mieru", "mierus", "socks", "socks5") &&
            userPass.size == 2
        val protocol = when {
            isHy2 -> "hysteria2"
            scheme == "wg" || scheme == "wireguard" -> "wireguard"
            scheme == "awg" -> "amneziawg"
            scheme == "mierus" -> "mieru"
            scheme == "socks" -> "socks5"
            else -> scheme
        }
        val extras = LinkedHashMap<String, String>()
        fun extra(key: String, vararg paramKeys: String) {
            for (pk in paramKeys) {
                val v = q(pk)
                if (v.isNotEmpty()) { extras[key] = v; return }
            }
        }
        when (protocol) {
            "tuic" -> {
                extra("congestion-controller", "congestion-controller", "congestion_control", "congestion")
                extra("udp-relay-mode", "udp-relay-mode", "udp_relay_mode")
                extra("reduce-rtt", "reduce-rtt", "reduce_rtt")
                extra("heartbeat-interval", "heartbeat-interval", "heartbeat")
                extra("disable-sni", "disable-sni", "disable_sni")
            }
            "anytls" -> {
                extra("idle-session-check-interval", "idle-session-check-interval")
                extra("idle-session-timeout", "idle-session-timeout")
                extra("min-idle-session", "min-idle-session")
            }
            "wireguard", "amneziawg" -> {
                extras["private-key"] = q("privatekey").ifEmpty { q("private-key") }.ifEmpty { secret }
                extra("public-key", "publickey", "public-key", "pbk")
                extra("pre-shared-key", "presharedkey", "pre-shared-key", "psk")
                extra("ip", "address", "ip")
                extra("ipv6", "ipv6")
                extra("allowed-ips", "allowedips", "allowed-ips")
                extra("reserved", "reserved")
                extra("mtu", "mtu")
                extra("persistent-keepalive", "persistentkeepalive", "persistent-keepalive", "keepalive")
                for (k in listOf("jc", "jmin", "jmax", "s1", "s2", "h1", "h2", "h3", "h4")) extra(k, k)
            }
            "mieru" -> {
                extra("transport", "transport", "protocol")
                extra("multiplexing", "multiplexing", "mux")
                if (portHopping.isEmpty()) portHopping = q("port-range").ifEmpty { q("ports") }
            }
            "shadowsocks" -> {
                extra("plugin", "plugin")
                extra("plugin-opts", "plugin-opts")
            }
        }
        val skipCert = listOf(
            "insecure", "allowinsecure", "allow-insecure", "allow_insecure",
            "skip-cert-verify", "skipcertverify", "tls-insecure",
        ).any { q(it).lowercase() in setOf("1", "true", "yes") }
        val pbk = normalizeRealityKey(
            q("pbk").ifEmpty { q("publickey") }.ifEmpty { q("public-key") }
                .ifEmpty { q("public_key") }.ifEmpty { q("reality-pbk") },
        )
        // Some panels emit REALITY nodes as security=tls (or omit
        // security) while still carrying pbk/sid. The server is a
        // REALITY inbound: plain TLS gets forwarded to the dest site
        // and dies with an x509 name mismatch (fake-SNI dest cert),
        // while the same node connects when reality-opts are sent.
        // A pbk on a vless/trojan link therefore means REALITY.
        val securityRaw = q("security", defaultSec).lowercase()
        val security = if (pbk.isNotEmpty() && protocol in setOf("vless", "trojan")) {
            "reality"
        } else {
            securityRaw
        }

        return NodeDetails(
            protocol = protocol,
            host = host,
            port = port,
            secret = secret,
            net = net,
            headerType = q("headerType", "none").lowercase(),
            security = security,
            sni = q("sni").ifEmpty { q("peer").ifEmpty { host } },
            hostHeader = q("host"),
            path = path,
            fp = q("fp", "chrome"),
            alpn = q("alpn", ""),
            pbk = pbk,
            sid = q("sid").ifEmpty { q("shortid") }.ifEmpty { q("short-id") }
                .ifEmpty { q("short_id") }.lowercase().removePrefix("0x"),
            spx = q("spx").ifEmpty { q("spiderx") }.ifEmpty { q("spider-x") }
                .ifEmpty { q("spider_x") },
            flow = q("flow", ""),
            encryption = q("encryption", "none"),
            mode = q("mode", ""),
            serviceName = q("serviceName").ifEmpty { q("path", "") },
            pcs = normalizeCertPin(
                q("pcs").ifEmpty { q("pinsha256", "") }.ifEmpty { q("pin-sha256", "") }
                    .ifEmpty { q("pinnedpeercertsha256", "") },
            ),
            vcn = q("vcn", "").ifEmpty { q("verifypeercertbyname", "") }
                .ifEmpty { q("verify-peer-cert-by-name", "") },
            obfs = q("obfs", ""),
            obfsPassword = q("obfs-password", ""),
            portHopping = portHopping,
            username = if (hasUserPass) userPass[0] else "",
            password = if (hasUserPass) userPass[1] else "",
            uuid = if (scheme == "tuic" && hasUserPass) userPass[0] else "",
            skipCertVerify = skipCert,
            extras = extras,
        )
    }

    /**
     * ssr://base64(host:port:protocol:method:obfs:base64(password)/?params)
     * — the classic ShadowsocksR share format.
     */
    private fun parseSsr(config: String): NodeDetails? {
        val body = config.substring(6).substringBefore("#").trim()
        val decoded = safeBase64Decode(body)
        if (decoded.isEmpty()) return null
        val main = decoded.substringBefore("/?")
        val query = decoded.substringAfter("/?", "")
        val parts = main.split(":")
        if (parts.size < 6) return null
        val host = parts[0].trim().trim('[', ']')
        val port = parts[1].trim().toIntOrNull() ?: return null
        if (host.isEmpty() || port !in 1..65535) return null
        val password = safeBase64Decode(parts[5].trim())
        if (password.isEmpty()) return null
        val params = parseQueryParams(query)
        fun param(key: String): String =
            params[key]?.let { safeBase64Decode(it) }?.takeIf { it.isNotEmpty() }
                ?: params[key].orEmpty()
        val extras = LinkedHashMap<String, String>()
        extras["protocol"] = parts[2].trim().ifEmpty { "origin" }
        param("protoparam").takeIf { it.isNotEmpty() }?.let { extras["protocol-param"] = it }
        extras["obfs"] = parts[4].trim().ifEmpty { "plain" }
        param("obfsparam").takeIf { it.isNotEmpty() }?.let { extras["obfs-param"] = it }
        return NodeDetails(
            protocol = "ssr",
            host = host,
            port = port,
            method = parts[3].trim(),
            password = password,
            extras = extras,
        )
    }

    /**
     * WireGuard / AmneziaWG .conf profile -> wireguard:// share URI, so the
     * whole pipeline (dedup, scan, pin, backup) treats it like any node.
     * Returns null when required keys are missing.
     */
    fun parseWireGuardConfToUri(conf: String): String? {
        val fields = LinkedHashMap<String, String>()
        var section = ""
        for (rawLine in conf.lineSequence()) {
            val line = rawLine.substringBefore("#").substringBefore(";").trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.trim('[', ']').trim().lowercase()
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            if (value.isNotEmpty()) fields["$section.$key"] = value
        }
        val privateKey = fields["interface.privatekey"] ?: return null
        val publicKey = fields["peer.publickey"] ?: return null
        val endpoint = fields["peer.endpoint"] ?: return null
        val host: String
        val port: Int
        if (endpoint.startsWith("[")) {
            val close = endpoint.indexOf(']')
            if (close <= 0) return null
            host = endpoint.substring(0, close + 1)
            port = endpoint.substring(close + 1).trimStart(':').toIntOrNull() ?: return null
        } else {
            host = endpoint.substringBeforeLast(":")
            port = endpoint.substringAfterLast(":").toIntOrNull() ?: return null
        }
        if (host.isEmpty() || port !in 1..65535) return null
        val isAwg = listOf("jc", "jmin", "jmax", "s1", "s2", "h1", "h2", "h3", "h4")
            .any { fields.containsKey("interface.$it") }
        val qp = buildList {
            add("publicKey=${urlEncode(publicKey)}")
            fields["peer.presharedkey"]?.let { add("presharedKey=${urlEncode(it)}") }
            fields["interface.address"]?.let { add("address=${urlEncode(it)}") }
            fields["peer.allowedips"]?.let { add("allowedIPs=${urlEncode(it)}") }
            fields["interface.mtu"]?.let { add("mtu=${urlEncode(it)}") }
            fields["peer.persistentkeepalive"]?.let { add("persistentKeepalive=${urlEncode(it)}") }
            for (k in listOf("jc", "jmin", "jmax", "s1", "s2", "h1", "h2", "h3", "h4")) {
                fields["interface.$k"]?.let { add("$k=${urlEncode(it)}") }
            }
        }.joinToString("&")
        val scheme = if (isAwg) "awg" else "wireguard"
        return "$scheme://${urlEncode(privateKey)}@$host:$port?$qp"
    }

    private fun parseRobustUri(raw: String): URI? {
        return runCatching { URI(raw) }.getOrNull() ?: runCatching {
            val qIdx = raw.indexOf("?")
            val base = if (qIdx == -1) raw else raw.substring(0, qIdx)
            val query = if (qIdx == -1) "" else raw.substring(qIdx + 1)
                .replace("|", "%7C")
                .replace("^", "%5E")
                .replace(" ", "%20")
                .replace("\"", "%22")
                .replace("{", "%7B")
                .replace("}", "%7D")
                .replace("<", "%3C")
                .replace(">", "%3E")
                .replace("`", "%60")
                .replace("\\", "%5C")
            val safeBase = base.replace(" ", "%20")
            URI(if (qIdx == -1) safeBase else "$safeBase?$query")
        }.getOrNull()
    }

    private val CANONICAL_QUERY_KEYS = mapOf(
        "servicename" to "serviceName",
        "headertype" to "headerType",
    )

    fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        // Some panels/aggregators HTML-escape the query (&amp;), which
        // would rename every key after the first to "amp;pbk" etc. and
        // silently drop the REALITY key while sni/security survive.
        val cleaned = rawQuery.replace("&amp;", "&", ignoreCase = true)
        val out = LinkedHashMap<String, String>()
        for (pair in cleaned.split("&")) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf("=")
            val rawKey = if (idx == -1) pair else pair.substring(0, idx)
            val lower = urlDecode(rawKey).trim().lowercase()
            if (lower.isEmpty()) continue
            val k = CANONICAL_QUERY_KEYS[lower] ?: lower
            val v = if (idx == -1) "" else urlDecode(pair.substring(idx + 1))
            // Duplicate keys: first non-empty wins (panels emit e.g.
            // "pbk=&...&pbk=<real>" or the reverse).
            val existing = out[k]
            if (existing.isNullOrEmpty() && v.isNotEmpty()) out[k] = v
            else if (existing == null) out[k] = v
        }
        return out
    }

    private fun urlDecode(value: String): String {
        return runCatching {
            URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(value)
    }

    fun extractRemark(rawConfig: String): String {
        val remark = if (rawConfig.startsWith("vmess://", ignoreCase = true)) {
            val payload = rawConfig.substring(8).substringBefore("#").trim()
            val decoded = safeBase64Decode(payload)
            try {
                JSONObject(decoded).optString("ps", "").trim()
            } catch (_: Throwable) {
                ""
            }
        } else {
            val frag = rawConfig.substringAfter("#", "")
            if (frag.isEmpty()) "" else urlDecode(frag).trim()
        }
        return if (remark.lowercase() in GENERIC_OUTBOUND_TAGS) "" else remark
    }

    /**
     * Checks a DNS-resolved [InetAddress] against all private, loopback, link-local,
     * CGNAT, multicast, reserved, IPv4-mapped IPv6, NAT64, 6to4, and Teredo ranges.
     */
    fun isPrivateOrLoopbackInetAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        if (addr is Inet4Address && bytes.size == 4) {
            val v4 = ((bytes[0].toInt() and 0xFF).toLong() shl 24) or
                ((bytes[1].toInt() and 0xFF).toLong() shl 16) or
                ((bytes[2].toInt() and 0xFF).toLong() shl 8) or
                (bytes[3].toInt() and 0xFF).toLong()
            return isBlockedIpv4(v4)
        }
        if (addr is Inet6Address && bytes.size == 16) {
            return isBlockedIpv6Bytes(bytes)
        }
        return false
    }

    fun isPrivateOrLoopbackHost(host: String): Boolean {
        var h = host.trim().lowercase().trim('[', ']')
        h = h.substringBefore("%25").substringBefore('%') // zone id
        h = h.trimEnd('.')
        if (h.isEmpty()) return true
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") ||
            h.endsWith(".internal") || h.endsWith(".home.arpa") || h.endsWith(".lan")
        ) {
            return true
        }
        if (':' in h) return isBlockedIpv6(h)
        parseInetAtonIpv4(h)?.let { return isBlockedIpv4(it) }
        if (h.split('.').all { part -> NUMERIC_HOST_PART_REGEX.matches(part) }) return true
        return false
    }

    private val NUMERIC_HOST_PART_REGEX = Regex("0[xX][0-9a-fA-F]+|[0-9]+")

    fun isBlockedSubscriptionUrl(url: String): Boolean {
        val u = url.trim()
        val schemeEnd = u.indexOf("://")
        if (schemeEnd <= 0) return true
        val scheme = u.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return true
        val authority = u.substring(schemeEnd + 3)
            .substringBefore('/').substringBefore('?').substringBefore('#')
        val hostPort = authority.substringAfterLast('@')
        val rawHost = if (hostPort.startsWith("[")) {
            hostPort.substringBefore(']').removePrefix("[")
        } else {
            hostPort.substringBefore(':')
        }
        if (rawHost.isEmpty()) return true
        val host = if ('%' in rawHost && ':' !in rawHost) {
            urlDecode(rawHost)
        } else {
            rawHost
        }
        if ('%' in host && ':' !in host) return true
        return isPrivateOrLoopbackHost(host)
    }

    private fun parseInetAtonIpv4(host: String): Long? {
        val parts = host.split('.')
        if (parts.size > 4) return null
        val values = LongArray(parts.size)
        for ((i, part) in parts.withIndex()) {
            if (part.isEmpty()) return null
            values[i] = when {
                part.startsWith("0x", ignoreCase = true) ->
                    part.substring(2).takeIf { it.isNotEmpty() }?.toLongOrNull(16) ?: return null
                part.length > 1 && part.startsWith("0") ->
                    if (part.all { it in '0'..'7' }) part.toLongOrNull(8) ?: return null else return null
                part.all { it.isDigit() } -> part.toLongOrNull() ?: return null
                else -> return null
            }
            if (values[i] < 0L) return null
        }
        val n = parts.size
        for (i in 0 until n - 1) {
            if (values[i] > 255L) return null
        }
        val lastLimit = 1L shl (8 * (5 - n))
        if (values[n - 1] >= lastLimit) return null
        var result = values[n - 1]
        for (i in 0 until n - 1) {
            result = result or (values[i] shl (24 - 8 * i))
        }
        return result
    }

    private fun isBlockedIpv4(value: Long): Boolean {
        val a = ((value shr 24) and 0xFF).toInt()
        val b = ((value shr 16) and 0xFF).toInt()
        val c = ((value shr 8) and 0xFF).toInt()
        return a == 0 ||
            a == 10 ||
            a == 127 ||
            (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 192 && b == 0 && c == 0) ||
            (a == 198 && (b == 18 || b == 19)) ||
            a >= 224
    }

    private fun isBlockedIpv6Bytes(bytes: ByteArray): Boolean {
        fun byteAt(i: Int): Int = bytes[i].toInt() and 0xFF
        if (bytes.all { it.toInt() == 0 }) return true
        if ((0 until 15).all { byteAt(it) == 0 } && byteAt(15) == 1) return true
        if (byteAt(0) == 0xFF) return true
        if (byteAt(0) and 0xFE == 0xFC) return true
        if (byteAt(0) == 0xFE && byteAt(1) and 0xC0 == 0x80) return true
        if (byteAt(0) == 0xFE && byteAt(1) and 0xC0 == 0xC0) return true
        fun embeddedIpv4(offset: Int): Long =
            (byteAt(offset).toLong() shl 24) or (byteAt(offset + 1).toLong() shl 16) or
                (byteAt(offset + 2).toLong() shl 8) or byteAt(offset + 3).toLong()
        if ((0 until 10).all { byteAt(it) == 0 } &&
            ((byteAt(10) == 0xFF && byteAt(11) == 0xFF) || (byteAt(10) == 0 && byteAt(11) == 0))
        ) {
            return isBlockedIpv4(embeddedIpv4(12))
        }
        if (byteAt(0) == 0x00 && byteAt(1) == 0x64 && byteAt(2) == 0xFF && byteAt(3) == 0x9B &&
            (4 until 12).all { byteAt(it) == 0 }
        ) {
            return isBlockedIpv4(embeddedIpv4(12))
        }
        if (byteAt(0) == 0x00 && byteAt(1) == 0x64 && byteAt(2) == 0xFF && byteAt(3) == 0x9B &&
            byteAt(4) == 0x00 && byteAt(5) == 0x01
        ) {
            return true
        }
        if (byteAt(0) == 0x20 && byteAt(1) == 0x02) {
            return isBlockedIpv4(embeddedIpv4(2))
        }
        if (byteAt(0) == 0x20 && byteAt(1) == 0x01 && byteAt(2) == 0 && byteAt(3) == 0) {
            return isBlockedIpv4(embeddedIpv4(4))
        }
        return false
    }

    private fun isBlockedIpv6(host: String): Boolean {
        val bytes = parseIpv6Bytes(host) ?: return true
        return isBlockedIpv6Bytes(bytes)
    }

    private fun parseIpv6Bytes(host: String): ByteArray? {
        fun parseSide(side: String): List<Int>? {
            if (side.isEmpty()) return emptyList()
            val groups = ArrayList<Int>()
            val parts = side.split(':')
            for ((index, part) in parts.withIndex()) {
                if (part.isEmpty()) return null
                if ('.' in part) {
                    if (index != parts.lastIndex) return null
                    val v4 = parseInetAtonIpv4(part) ?: return null
                    groups.add(((v4 shr 16) and 0xFFFF).toInt())
                    groups.add((v4 and 0xFFFF).toInt())
                } else {
                    if (part.length > 4 || !part.all { it in '0'..'9' || it in 'a'..'f' }) return null
                    groups.add(part.toInt(16))
                }
            }
            return groups
        }
        val halves = host.split("::")
        if (halves.size > 2) return null
        val groups: List<Int> = if (halves.size == 1) {
            val parsed = parseSide(halves[0]) ?: return null
            if (parsed.size != 8) return null
            parsed
        } else {
            val left = parseSide(halves[0]) ?: return null
            val right = parseSide(halves[1]) ?: return null
            if (left.size + right.size > 7) return null
            left + List(8 - left.size - right.size) { 0 } + right
        }
        val bytes = ByteArray(16)
        for ((i, group) in groups.withIndex()) {
            bytes[i * 2] = (group shr 8).toByte()
            bytes[i * 2 + 1] = group.toByte()
        }
        return bytes
    }

    fun deduplicate(
        rawConfigs: List<String>,
        skipPrivateHosts: Boolean = true,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
        onTruncated: (() -> Unit)? = null,
    ): List<ParsedNode> {
        val seen = HashSet<String>()
        val result = ArrayList<ParsedNode>()
        val total = rawConfigs.size
        for (i in rawConfigs.indices) {
            if (i % 250 == 0 && isCancelled()) throw CancellationException("deduplicate cancelled")
            if (result.size >= MAX_EXTRACTED_CONFIGS) {
                onTruncated?.invoke()
                break
            }
            val raw = rawConfigs[i]
            val details = parseConfig(raw)
            if (details != null &&
                (!skipPrivateHosts || !isPrivateOrLoopbackHost(details.host))
            ) {
                val key = details.dedupKey()
                if (key !in seen) {
                    val built = try {
                        XrayConfigBuilder.buildOutbound(details, "chk", allowInsecure = false)
                            ?: MihomoConfigBuilder.buildProxy(details, "chk")
                    } catch (_: Throwable) {
                        null
                    }
                    if (built != null) {
                        seen.add(key)
                        result.add(ParsedNode(rawConfig = raw, details = details))
                    }
                }
            }
            val done = i + 1
            if (onProgress != null && (done % 250 == 0 || done == total)) {
                onProgress(done, total)
            }
        }
        return result
    }
}