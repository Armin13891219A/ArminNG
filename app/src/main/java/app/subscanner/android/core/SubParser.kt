package app.subscanner.android.core

import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder

object SubParser {

    val SUPPORTED_SCHEMES = listOf(
        "vless://",
        "vmess://",
        "trojan://",
        "ss://",
        "hy2://",
        "hysteria2://",
    )

    private val VALID_VMESS_CIPHERS = setOf("auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero")

    private val ZERO_WIDTH_REGEX = Regex("[\\uFEFF\\u200B-\\u200D\\u2060\\u00A0]")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val URL_ENCODED_SCHEME_REGEX = Regex("(?:vless|vmess|trojan|ss|hy2|hysteria2)%3A%2F%2F", RegexOption.IGNORE_CASE)
    private val HTTP_URL_REGEX = Regex("https?://[^\\s<>\"'`\\)\\]]+", RegexOption.IGNORE_CASE)
    private val HY2_PORT_HOP_REGEX = Regex(
        "^((?:hy2|hysteria2)://(?:[^@/?#]+@)?(?:\\[[^\\]]+\\]|[^:/?#]+)):(\\d+-\\d+(?:,\\d+(?:-\\d+)?)*)([/?#]|$)",
        RegexOption.IGNORE_CASE,
    )

    fun safeBase64Decode(raw: String): String {
        val cleaned = raw
            .replace(ZERO_WIDTH_REGEX, "")
            .replace(WHITESPACE_REGEX, "")
            .trim()
        if (cleaned.isEmpty()) return ""
        return runCatching {
            String(Base64Compat.decode(cleaned), Charsets.UTF_8)
        }.recoverCatching {
            String(Base64Compat.decodeLenient(cleaned), Charsets.UTF_8)
        }.getOrDefault("")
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

    private fun extractLinesFromPlain(text: String): List<String> {
        val out = LinkedHashSet<String>()
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.replace(ZERO_WIDTH_REGEX, "").trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEach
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
        return out.toList()
    }

    /** Extracts safe public HTTP(S) subscription URLs from raw clipboard text (supports multi-line paste). */
    fun extractSubscriptionUrls(rawText: String): List<String> {
        val cleaned = rawText.replace(ZERO_WIDTH_REGEX, "").trim()
        if (cleaned.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        HTTP_URL_REGEX.findAll(cleaned).forEach { m ->
            val u = m.value.trimEnd('.', ',', ';')
            if (u.length > 10 && SubFetcher.isSafePublicHttpUrl(u)) {
                out.add(u)
            }
        }
        return out.toList()
    }

    fun extractConfigLines(rawContent: String): List<String> {
        val trimmed = rawContent.replace(ZERO_WIDTH_REGEX, "").trim()
        if (trimmed.isEmpty()) return emptyList()

        // 1. Direct plain share links
        if (hasSupportedScheme(trimmed)) {
            val direct = extractLinesFromPlain(trimmed)
            if (direct.isNotEmpty()) return direct
        }

        // 2. URL-encoded share links
        if (URL_ENCODED_SCHEME_REGEX.containsMatchIn(trimmed)) {
            val decodedUrl = urlDecode(trimmed)
            if (hasSupportedScheme(decodedUrl)) {
                val res = extractLinesFromPlain(decodedUrl)
                if (res.isNotEmpty()) return res
            }
        }

        // 3. Whole-body Base64 (up to 2 passes for double-encoded subscriptions)
        var candidate = trimmed
        repeat(2) {
            val decoded = safeBase64Decode(candidate).replace(ZERO_WIDTH_REGEX, "").trim()
            if (decoded.isEmpty() || decoded == candidate) return@repeat
            if (hasSupportedScheme(decoded)) {
                val res = extractLinesFromPlain(decoded)
                if (res.isNotEmpty()) return res
            }
            if (URL_ENCODED_SCHEME_REGEX.containsMatchIn(decoded)) {
                val urlDec = urlDecode(decoded)
                val res = extractLinesFromPlain(urlDec)
                if (res.isNotEmpty()) return res
            }
            candidate = decoded
        }

        // 4. Comment-prefixed Base64
        val nonCommentLines = trimmed.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") && !it.startsWith("REM ", ignoreCase = true) }
            .toList()
        if (nonCommentLines.isNotEmpty() && nonCommentLines.size < trimmed.lines().size) {
            val joined = nonCommentLines.joinToString("")
            val decoded = safeBase64Decode(joined).replace(ZERO_WIDTH_REGEX, "").trim()
            if (hasSupportedScheme(decoded)) {
                val res = extractLinesFromPlain(decoded)
                if (res.isNotEmpty()) return res
            }
            if (decoded.startsWith("{") || decoded.startsWith("[")) {
                val jsonRes = extractFromJsonConfig(decoded)
                if (jsonRes.isNotEmpty()) return jsonRes
            }
        }

        // 5. Individual Base64-encoded lines inside a mixed subscription
        val perLineOut = LinkedHashSet<String>()
        nonCommentLines.forEach { line ->
            if (line.length >= 40 && !line.contains("://") && !line.contains(' ') && !line.contains(':')) {
                val dec = safeBase64Decode(line).replace(ZERO_WIDTH_REGEX, "").trim()
                if (hasSupportedScheme(dec)) {
                    perLineOut.addAll(extractLinesFromPlain(dec))
                }
            }
        }
        if (perLineOut.isNotEmpty()) return perLineOut.toList()

        // 6. Xray / Sing-box JSON subscription bodies
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val jsonRes = extractFromJsonConfig(trimmed)
            if (jsonRes.isNotEmpty()) return jsonRes
        }

        // 7. Clash / Mihomo YAML subscription bodies
        if (trimmed.contains("proxies:", ignoreCase = true)) {
            val yamlRes = extractFromClashYaml(trimmed)
            if (yamlRes.isNotEmpty()) return yamlRes
        }

        return emptyList()
    }

    private fun urlEncode(value: String): String = runCatching {
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
    }.getOrDefault(value)

    private fun extractFromJsonConfig(raw: String): List<String> {
        val out = LinkedHashSet<String>()
        runCatching {
            val objects = ArrayList<JSONObject>()
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) {
                val arr = org.json.JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(objects::add)
                }
            } else {
                objects.add(JSONObject(trimmed))
            }
            for (root in objects) {
                val defaultRemark = root.optString("remarks", root.optString("ps", "")).trim()
                val outbounds = root.optJSONArray("outbounds")
                if (outbounds != null) {
                    for (i in 0 until outbounds.length()) {
                        val ob = outbounds.optJSONObject(i) ?: continue
                        jsonOutboundToUri(ob, defaultRemark)?.let(out::add)
                    }
                } else {
                    jsonOutboundToUri(root, defaultRemark)?.let(out::add)
                }
            }
        }
        return out.toList()
    }

    private fun jsonOutboundToUri(ob: JSONObject, fallbackRemark: String): String? {
        val proto = ob.optString("protocol", ob.optString("type", "")).trim().lowercase()
        val remark = ob.optString("tag", fallbackRemark).trim().ifEmpty { fallbackRemark }
        val frag = if (remark.isNotEmpty()) "#${urlEncode(remark)}" else ""

        // Sing-box flat format has server/server_port on root object.
        if (ob.has("server") && ob.has("server_port")) {
            val host = ob.optString("server", "").trim()
            val port = ob.optInt("server_port", 0)
            if (host.isEmpty() || port !in 1..65535) return null
            val formattedHost = if (":" in host && !host.startsWith("[")) "[$host]" else host
            val tlsObj = ob.optJSONObject("tls")
            val tlsEnabled = tlsObj?.optBoolean("enabled", false) == true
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
                    val obfsObj = ob.optJSONObject("obfs")
                    val obfsType = obfsObj?.optString("type", "")?.trim().orEmpty()
                    val obfsPw = obfsObj?.optString("password", "")?.trim().orEmpty()
                    val qp = buildList {
                        if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                        if (obfsType.isNotEmpty()) add("obfs=${urlEncode(obfsType)}")
                        if (obfsPw.isNotEmpty()) add("obfs-password=${urlEncode(obfsPw)}")
                    }.joinToString("&")
                    val qStr = if (qp.isNotEmpty()) "?$qp" else ""
                    val auth = if (pw.isNotEmpty()) "${urlEncode(pw)}@" else ""
                    "hy2://$auth$formattedHost:$port$qStr$frag"
                }
                else -> null
            }
        }

        // Xray JSON outbound format
        val settings = ob.optJSONObject("settings") ?: return null
        val stream = ob.optJSONObject("streamSettings")
        val net = stream?.optString("network", "tcp")?.trim()?.lowercase()?.let { if (it == "raw") "tcp" else it } ?: "tcp"
        val sec = stream?.optString("security", "none")?.trim()?.lowercase() ?: "none"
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

    private fun extractFromClashYaml(yaml: String): List<String> {
        val out = LinkedHashSet<String>()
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
                        if (vRaw.isEmpty()) {
                            map[k] = LinkedHashMap<String, Any>()
                        } else {
                            map[k] = cleanYamlValue(vRaw)
                        }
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
                if (vRaw.isEmpty()) {
                    target.map[k] = LinkedHashMap<String, Any>()
                } else {
                    target.map[k] = cleanYamlValue(vRaw)
                }
                target.lastKey = k
            }
        }
        flushCurrent()
        return out.toList()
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
        val port = str(m, "port").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (type.isEmpty() || host.isEmpty()) return null
        val name = str(m, "name")
        val frag = if (name.isNotEmpty()) "#${urlEncode(name)}" else ""
        val fh = if (":" in host && !host.startsWith("[")) "[$host]" else host
        val net = str(m, "network").lowercase().ifEmpty { "tcp" }
        val tls = str(m, "tls").equals("true", ignoreCase = true)
        val sni = str(m, "servername", "sni")
        val fp = str(m, "client-fingerprint", "fp")
        val alpn = strList(m, "alpn").joinToString(",")
        val pcs = str(m, "fingerprint")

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
                val sec = if (pbk.isNotEmpty()) "reality" else if (tls || str(m, "tls").isEmpty()) "tls" else "none"
                val qp = buildList {
                    add("type=${urlEncode(net)}")
                    add("security=$sec")
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (fp.isNotEmpty()) add("fp=${urlEncode(fp)}")
                    if (alpn.isNotEmpty()) add("alpn=${urlEncode(alpn)}")
                    if (pbk.isNotEmpty()) add("pbk=${urlEncode(pbk)}")
                    if (sid.isNotEmpty()) add("sid=${urlEncode(sid)}")
                    if (spx.isNotEmpty()) add("spx=${urlEncode(spx)}")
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
                "ss://$userB64@$fh:$port$frag"
            }
            "hysteria2", "hy2" -> {
                val pw = str(m, "password")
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
                val auth = if (pw.isNotEmpty()) "${urlEncode(pw)}@" else ""
                "hy2://$auth$fh:$port$qStr$frag"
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
        return runCatching {
            when {
                config.startsWith("vmess://", ignoreCase = true) -> parseVmess(config)
                config.startsWith("ss://", ignoreCase = true) -> parseShadowsocks(config)
                config.startsWith("vless://", ignoreCase = true) ||
                    config.startsWith("trojan://", ignoreCase = true) ||
                    config.startsWith("hy2://", ignoreCase = true) ||
                    config.startsWith("hysteria2://", ignoreCase = true) -> parseUriScheme(config)
                else -> null
            }
        }.getOrNull()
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
        return NodeDetails(
            protocol = "shadowsocks",
            host = host,
            port = port,
            method = method,
            password = password,
            net = "tcp",
            security = "none",
            sni = host,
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
        val rawPort = uri.port
        val port = if (rawPort == -1) 443 else rawPort
        if (host.isEmpty() || port !in 1..65535) return null
        val secret = urlDecode(uri.rawUserInfo ?: "").trim()
        if ((!isHy2 && secret.isEmpty()) || secret.any { it.isWhitespace() }) return null

        // parseQueryParams already decodes keys & values once (avoid double URL-decoding!)
        val params = parseQueryParams(uri.rawQuery)
        fun q(key: String, default: String = ""): String = params[key]?.trim().orEmpty().ifEmpty { default }

        if (isHy2 && portHopping.isEmpty()) {
            portHopping = q("mport")
        }

        val defaultSec = if (scheme in setOf("trojan", "hy2", "hysteria2")) "tls" else "none"
        val netRaw = q("type", "tcp").lowercase()
        val net = if (netRaw == "raw") "tcp" else netRaw
        val path = q("path", "/").ifEmpty { "/" }

        return NodeDetails(
            protocol = if (isHy2) "hysteria2" else scheme,
            host = host,
            port = port,
            secret = secret,
            net = net,
            headerType = q("headerType", "none").lowercase(),
            security = q("security", defaultSec).lowercase(),
            sni = q("sni").ifEmpty { q("peer").ifEmpty { host } },
            hostHeader = q("host"),
            path = path,
            fp = q("fp", "chrome"),
            alpn = q("alpn", ""),
            pbk = q("pbk", ""),
            sid = q("sid", ""),
            spx = q("spx", ""),
            flow = q("flow", ""),
            encryption = q("encryption", "none"),
            mode = q("mode", ""),
            serviceName = q("serviceName").ifEmpty { q("path", "") },
            pcs = q("pcs").ifEmpty { q("pinSHA256", "") },
            vcn = q("vcn", ""),
            obfs = q("obfs", ""),
            obfsPassword = q("obfs-password", ""),
            portHopping = portHopping,
        )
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

    fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split("&")) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf("=")
            if (idx == -1) {
                val k = urlDecode(pair)
                if (k.isNotEmpty()) out.putIfAbsent(k, "")
            } else {
                val k = urlDecode(pair.substring(0, idx))
                val v = pair.substring(idx + 1)
                if (k.isNotEmpty()) out.putIfAbsent(k, urlDecode(v))
            }
        }
        return out
    }

    private fun urlDecode(value: String): String {
        return runCatching {
            URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(value)
    }

    fun extractRemark(rawConfig: String): String {
        if (rawConfig.startsWith("vmess://", ignoreCase = true)) {
            val payload = rawConfig.substring(8).substringBefore("#").trim()
            val decoded = safeBase64Decode(payload)
            return runCatching { JSONObject(decoded).optString("ps", "").trim() }.getOrDefault("")
        }
        val frag = rawConfig.substringAfter("#", "")
        return if (frag.isEmpty()) "" else urlDecode(frag).trim()
    }

    private fun isPrivateIpv4Bytes(b0: Int, b1: Int, b2: Int): Boolean {
        return b0 == 0 ||
            b0 == 10 ||
            b0 == 127 ||
            (b0 == 100 && b1 in 64..127) ||
            (b0 == 169 && b1 == 254) ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 192 && b1 == 0 && b2 == 0) ||
            (b0 == 198 && (b1 == 18 || b1 == 19)) ||
            b0 >= 224
    }

    fun isPrivateOrLoopbackInetAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        if (addr is Inet4Address && bytes.size == 4) {
            return isPrivateIpv4Bytes(bytes[0].toInt() and 0xFF, bytes[1].toInt() and 0xFF, bytes[2].toInt() and 0xFF)
        }
        if (addr is Inet6Address && bytes.size == 16) {
            val first = bytes[0].toInt() and 0xFF
            // Unique local fc00::/7
            if ((first and 0xFE) == 0xFC) return true
            // IPv4-mapped IPv6 ::ffff:a.b.c.d
            val isV4Mapped = (0..9).all { bytes[it] == 0.toByte() } &&
                bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
            if (isV4Mapped) {
                return isPrivateIpv4Bytes(bytes[12].toInt() and 0xFF, bytes[13].toInt() and 0xFF, bytes[14].toInt() and 0xFF)
            }
            // NAT64 64:ff9b::/96
            if (bytes[0] == 0x00.toByte() && bytes[1] == 0x64.toByte() &&
                bytes[2] == 0xFF.toByte() && bytes[3] == 0x9B.toByte()
            ) {
                return true
            }
        }
        return false
    }

    fun isPrivateOrLoopbackHost(host: String): Boolean {
        val h = host.trim().lowercase().trim('[', ']').substringBefore('%')
        if (h.isEmpty() || h == "localhost" || h.endsWith(".local") || h.endsWith(".localhost") || h.endsWith(".internal")) {
            return true
        }
        val parts = h.split(".")
        if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
            return isPrivateIpv4Bytes(parts[0].toInt(), parts[1].toInt(), parts[2].toInt())
        }
        if (h == "::" || h == "::1" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("ff") || h.startsWith("64:ff9b:")) {
            return true
        }
        // IPv4-mapped IPv6 literal forms: ::ffff:127.0.0.1 or ::ffff:7f00:1
        if (h.startsWith("::ffff:")) {
            val tail = h.removePrefix("::ffff:")
            if (tail.contains('.')) {
                val p = tail.split('.')
                if (p.size == 4 && p.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }) {
                    return isPrivateIpv4Bytes(p[0].toInt(), p[1].toInt(), p[2].toInt())
                }
            } else {
                val hex = tail.split(':')
                if (hex.size == 2) {
                    val hi = hex[0].toIntOrNull(16)
                    val lo = hex[1].toIntOrNull(16)
                    if (hi != null && lo != null) {
                        return isPrivateIpv4Bytes((hi ushr 8) and 0xFF, hi and 0xFF, (lo ushr 8) and 0xFF)
                    }
                }
            }
            return true
        }
        return false
    }

    fun deduplicate(
        rawConfigs: List<String>,
        skipPrivateHosts: Boolean = true,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): List<ParsedNode> {
        val seen = HashSet<String>(rawConfigs.size)
        val result = ArrayList<ParsedNode>()
        val total = rawConfigs.size
        for (i in rawConfigs.indices) {
            val raw = rawConfigs[i]
            val details = parseConfig(raw)
            if (details != null &&
                (!skipPrivateHosts || !isPrivateOrLoopbackHost(details.host)) &&
                seen.add(details.dedupKey()) &&
                XrayConfigBuilder.buildOutbound(details, "chk", allowInsecure = false) != null
            ) {
                result.add(ParsedNode(rawConfig = raw, details = details))
            }
            val done = i + 1
            if (onProgress != null && (done % 250 == 0 || done == total)) {
                onProgress(done, total)
            }
        }
        return result
    }
}