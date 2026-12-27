package app.subscanner.android.core

import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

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

    fun safeBase64Decode(raw: String): String {
        val cleaned = raw
            .replace(ZERO_WIDTH_REGEX, "")
            .replace(WHITESPACE_REGEX, "")
            .replace("-", "+")
            .replace("_", "/")
            .trim()
        if (cleaned.isEmpty()) return ""
        // Strip stray trailing '=' padding before re-padding to a multiple of 4.
        val body = cleaned.trimEnd('=')
        if (body.isEmpty()) return ""
        val pad = body.length % 4
        val padded = if (pad != 0) body + "=".repeat(4 - pad) else body
        return runCatching {
            String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
        }.recoverCatching {
            String(Base64.getMimeDecoder().decode(cleaned), Charsets.UTF_8)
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

    /** Extracts HTTP(S) subscription URLs from raw clipboard text (supports multi-line paste). */
    fun extractSubscriptionUrls(rawText: String): List<String> {
        val cleaned = rawText.replace(ZERO_WIDTH_REGEX, "").trim()
        if (cleaned.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        HTTP_URL_REGEX.findAll(cleaned).forEach { m ->
            val u = m.value.trimEnd('.', ',', ';')
            if (u.length > 10 && !u.startsWith("http://127.", true) && !u.startsWith("http://localhost", true)) {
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

        // 2. URL-encoded share links (some panels/proxies return vless%3A%2F%2F...)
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

        // 4. Comment-prefixed Base64 (e.g. "#profile-title: ..." followed by Base64 lines)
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
                val defaultRemark = root.optString("remarks", "")
                    .ifBlank { root.optString("ps", "") }
                    .ifBlank { root.optString("name", "") }
                    .trim()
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

    // Outbound tags that are routing labels, not config names. Full Xray JSON
    // configs (v2rayNG/Hiddify style) put the real name in the root "remarks"
    // field and tag every proxy outbound literally "proxy"; using that tag as
    // the remark made every manually-added config show up named "proxy".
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
                    "vmess://${Base64.getEncoder().encodeToString(j.toString().toByteArray(Charsets.UTF_8))}"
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
                    val userB64 = Base64.getUrlEncoder().withoutPadding().encodeToString("$method:$pw".toByteArray(Charsets.UTF_8))
                    "ss://$userB64@$formattedHost:$port$frag"
                }
                "hysteria2", "hy2" -> {
                    val pw = ob.optString("password", "").trim()
                    if (pw.isEmpty()) return null
                    val qp = if (sni.isNotEmpty()) "?sni=${urlEncode(sni)}" else ""
                    "hy2://${urlEncode(pw)}@$formattedHost:$port$qp$frag"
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
                    if (flow.isNotEmpty()) add("flow=${urlEncode(flow)}")
                    if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                    if (net in setOf("ws", "xhttp", "httpupgrade")) add("path=${urlEncode(path)}")
                    if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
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
                "vmess://${Base64.getEncoder().encodeToString(j.toString().toByteArray(Charsets.UTF_8))}"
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
                    if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                    if (net in setOf("ws", "xhttp", "httpupgrade")) add("path=${urlEncode(path)}")
                    if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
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
                val userB64 = Base64.getUrlEncoder().withoutPadding().encodeToString("$method:$pw".toByteArray(Charsets.UTF_8))
                "ss://$userB64@$fh:$port$frag"
            }
            else -> null
        }
    }

    private fun extractFromClashYaml(yaml: String): List<String> {
        val out = LinkedHashSet<String>()
        var inProxies = false
        var current = LinkedHashMap<String, String>()

        fun unquote(v: String): String = v.trim().trim('"', '\'')

        fun flushCurrent() {
            if (current.isEmpty()) return
            clashMapToUri(current)?.let(out::add)
            current = LinkedHashMap()
        }

        for (rawLine in yaml.lineSequence()) {
            val line = rawLine.trimEnd()
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (!inProxies) {
                if (trimmed.startsWith("proxies:", ignoreCase = true)) inProxies = true
                continue
            }
            // Leaving top-level proxies section
            if (!line.startsWith(" ") && !line.startsWith("\t") && !trimmed.startsWith("-")) {
                flushCurrent()
                break
            }
            // Inline flow map: - {name: foo, type: vless, server: ..., port: 443, ...}
            if (trimmed.startsWith("- {") && trimmed.endsWith("}")) {
                flushCurrent()
                val body = trimmed.removePrefix("- {").removeSuffix("}")
                val map = LinkedHashMap<String, String>()
                body.split(",").forEach { pair ->
                    val idx = pair.indexOf(":")
                    if (idx > 0) {
                        val k = pair.substring(0, idx).trim().lowercase()
                        val v = unquote(pair.substring(idx + 1))
                        if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
                    }
                }
                clashMapToUri(map)?.let(out::add)
                continue
            }
            if (trimmed.startsWith("- ")) {
                flushCurrent()
                val rest = trimmed.removePrefix("- ").trim()
                val idx = rest.indexOf(":")
                if (idx > 0) {
                    current[rest.substring(0, idx).trim().lowercase()] = unquote(rest.substring(idx + 1))
                }
                continue
            }
            val idx = trimmed.indexOf(":")
            if (idx > 0) {
                val k = trimmed.substring(0, idx).trim().lowercase()
                val v = unquote(trimmed.substring(idx + 1))
                if (k.isNotEmpty() && v.isNotEmpty() && k != "ws-opts" && k != "reality-opts" && k != "grpc-opts" && k != "headers") {
                    current.putIfAbsent(k, v)
                }
            }
        }
        flushCurrent()
        return out.toList()
    }

    private fun clashMapToUri(m: Map<String, String>): String? {
        val type = m["type"]?.lowercase() ?: return null
        val host = m["server"] ?: return null
        val port = m["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val name = m["name"].orEmpty()
        val frag = if (name.isNotEmpty()) "#${urlEncode(name)}" else ""
        val fh = if (":" in host && !host.startsWith("[")) "[$host]" else host
        val net = (m["network"] ?: "tcp").lowercase()
        val tls = m["tls"].equals("true", ignoreCase = true)
        val sni = m["servername"] ?: m["sni"].orEmpty()
        val fp = m["client-fingerprint"].orEmpty()
        val wsHost = m["host"].orEmpty()
        val path = m["path"] ?: "/"
        val pbk = m["public-key"].orEmpty()
        val sid = m["short-id"].orEmpty()
        val serviceName = m["grpc-service-name"].orEmpty()

        return when (type) {
            "vless" -> {
                val uuid = m["uuid"] ?: return null
                val sec = if (pbk.isNotEmpty()) "reality" else if (tls) "tls" else "none"
                val qp = buildList {
                    add("encryption=none")
                    add("type=${urlEncode(net)}")
                    add("security=$sec")
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (fp.isNotEmpty()) add("fp=${urlEncode(fp)}")
                    if (pbk.isNotEmpty()) add("pbk=${urlEncode(pbk)}")
                    if (sid.isNotEmpty()) add("sid=${urlEncode(sid)}")
                    m["flow"]?.takeIf { it.isNotEmpty() }?.let { add("flow=${urlEncode(it)}") }
                    if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                    if (net == "ws") add("path=${urlEncode(path)}")
                    if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
                }.joinToString("&")
                "vless://$uuid@$fh:$port?$qp$frag"
            }
            "vmess" -> {
                val uuid = m["uuid"] ?: return null
                val j = JSONObject()
                    .put("v", "2")
                    .put("ps", name)
                    .put("add", host)
                    .put("port", port.toString())
                    .put("id", uuid)
                    .put("aid", m["alterid"] ?: "0")
                    .put("scy", m["cipher"] ?: "auto")
                    .put("net", net)
                    .put("host", wsHost)
                    .put("path", if (net == "grpc") serviceName else path)
                    .put("tls", if (tls) "tls" else "")
                    .put("sni", sni)
                    .put("fp", fp)
                "vmess://${Base64.getEncoder().encodeToString(j.toString().toByteArray(Charsets.UTF_8))}"
            }
            "trojan" -> {
                val pw = m["password"] ?: return null
                val qp = buildList {
                    add("type=${urlEncode(net)}")
                    add("security=${if (tls) "tls" else "none"}")
                    if (sni.isNotEmpty()) add("sni=${urlEncode(sni)}")
                    if (fp.isNotEmpty()) add("fp=${urlEncode(fp)}")
                    if (wsHost.isNotEmpty()) add("host=${urlEncode(wsHost)}")
                    if (net == "ws") add("path=${urlEncode(path)}")
                    if (net == "grpc" && serviceName.isNotEmpty()) add("serviceName=${urlEncode(serviceName)}")
                }.joinToString("&")
                "trojan://${urlEncode(pw)}@$fh:$port?$qp$frag"
            }
            "ss" -> {
                val method = m["cipher"] ?: return null
                val pw = m["password"] ?: return null
                val userB64 = Base64.getUrlEncoder().withoutPadding().encodeToString("$method:$pw".toByteArray(Charsets.UTF_8))
                "ss://$userB64@$fh:$port$frag"
            }
            "hysteria2", "hy2" -> {
                val pw = m["password"] ?: return null
                val qp = if (sni.isNotEmpty()) "?sni=${urlEncode(sni)}" else ""
                "hy2://${urlEncode(pw)}@$fh:$port$qp$frag"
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
            path = json.optString("path", "/").trim().ifEmpty { "/" },
            fp = json.optString("fp", "chrome").trim().ifEmpty { "chrome" },
            alpn = json.optString("alpn", "").trim(),
        )
    }

    private fun parseShadowsocks(config: String): NodeDetails? {
        val body = config.substring(5).substringBefore("#").substringBefore("?").trim()
        val userPart: String
        val hostPort: String
        if ("@" in body) {
            val splitIdx = body.lastIndexOf("@")
            val rawUser = body.substring(0, splitIdx)
            hostPort = body.substring(splitIdx + 1)
            userPart = if (":" in rawUser) rawUser else safeBase64Decode(rawUser)
        } else {
            val decoded = safeBase64Decode(body)
            val splitIdx = decoded.lastIndexOf("@")
            if (splitIdx <= 0) return null
            userPart = decoded.substring(0, splitIdx)
            hostPort = decoded.substring(splitIdx + 1)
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
        val withoutFragment = config.substringBefore("#")
        val uri = parseRobustUri(withoutFragment) ?: return null
        val host = uri.host?.trim()?.trim('[', ']') ?: return null
        val port = uri.port
        if (host.isEmpty() || port !in 1..65535) return null
        val secret = urlDecode(uri.rawUserInfo ?: "").trim()
        if (secret.isEmpty() || secret.any { it.isWhitespace() }) return null

        val params = parseQueryParams(uri.rawQuery)
        fun q(key: String, default: String = ""): String = params[key]?.trim().orEmpty().ifEmpty { default }

        val defaultSec = if (scheme in setOf("trojan", "hy2", "hysteria2")) "tls" else "none"
        val netRaw = q("type", "tcp").lowercase()
        val net = if (netRaw == "raw") "tcp" else netRaw
        val path = urlDecode(q("path", "/")).ifEmpty { "/" }

        return NodeDetails(
            protocol = if (scheme == "hy2" || scheme == "hysteria2") "hysteria2" else scheme,
            host = host,
            port = port,
            secret = secret,
            net = net,
            headerType = q("headerType", "none").lowercase(),
            security = q("security", defaultSec).lowercase(),
            sni = q("sni").ifEmpty { host },
            hostHeader = q("host"),
            path = path,
            fp = q("fp", "chrome"),
            alpn = urlDecode(q("alpn", "")),
            pbk = q("pbk", ""),
            sid = q("sid", ""),
            spx = urlDecode(q("spx", "")),
            flow = q("flow", ""),
            encryption = q("encryption", "none"),
            mode = q("mode", ""),
            serviceName = urlDecode(q("serviceName").ifEmpty { q("path", "") }),
            pcs = q("pcs", ""),
            vcn = q("vcn", ""),
        )
    }

    private fun parseRobustUri(raw: String): URI? {
        return runCatching { URI(raw) }.getOrNull() ?: runCatching {
            // Some share links include unencoded brackets/spaces inside query values.
            val qIdx = raw.indexOf("?")
            if (qIdx == -1) return null
            val base = raw.substring(0, qIdx)
            val query = raw.substring(qIdx + 1)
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
            URI("$base?$query")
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
        val remark = if (rawConfig.startsWith("vmess://", ignoreCase = true)) {
            val payload = rawConfig.substring(8).substringBefore("#").trim()
            val decoded = safeBase64Decode(payload)
            runCatching { JSONObject(decoded).optString("ps", "").trim() }.getOrDefault("")
        } else {
            val frag = rawConfig.substringAfter("#", "")
            if (frag.isEmpty()) "" else urlDecode(frag).trim()
        }
        // Configs cached before the JSON remark fix carry the outbound tag
        // ("proxy") as their fragment/ps; treat it as unnamed so callers fall
        // back to host/exit IP instead of showing "proxy" for every node.
        return if (remark.lowercase() in GENERIC_OUTBOUND_TAGS) "" else remark
    }

    fun isPrivateOrLoopbackHost(host: String): Boolean {
        val h = host.trim().lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".localhost")) return true
        val parts = h.split(".")
        if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            return a == 10 ||
                a == 127 ||
                a == 0 ||
                (a == 169 && b == 254) ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 100 && b in 64..127)
        }
        if (h == "::1" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) return true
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
