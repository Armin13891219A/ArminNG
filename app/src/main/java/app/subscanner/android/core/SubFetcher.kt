package app.subscanner.android.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class GitHubRepoRef(
    val owner: String,
    val repo: String,
    val branch: String? = null,
    val subPath: String = "",
)

data class SubscriptionUserInfo(
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireEpochSec: Long = 0L,
)

data class PrivateSubFetchResult(
    val configs: List<String>,
    val userInfo: SubscriptionUserInfo?,
    val profileTitle: String?,
    val error: String = "",
)

class SubFetcher(
    private val client: OkHttpClient = defaultClient(),
) {

    companion object {
        private val GH_REPO_REGEX = Regex(
            "^https?://github\\.com/([^/\\s?#]+)/([^/\\s?#]+?)(?:\\.git)?(?:/tree/([^/\\s?#]+)(?:/([^?#]*))?)?/?(?:[?#].*)?$",
            RegexOption.IGNORE_CASE,
        )
        private const val MAX_BODY_BYTES = 6 * 1024 * 1024 // 6 MB safety cap
        private const val MAX_REPO_FILES = 12
        private val IGNORE_EXT = setOf(
            "py", "js", "ts", "kt", "java", "go", "rs", "c", "cpp", "h", "sh", "bat", "ps1",
            "yml", "yaml", "toml", "ini", "cfg", "xml", "html", "css", "json", "lock",
            "png", "jpg", "jpeg", "gif", "svg", "webp", "ico", "bmp", "pdf", "zip", "gz",
            "tar", "rar", "7z", "apk", "exe", "bin", "so", "dll", "mp4", "mp3", "ttf", "woff",
        )
        private val IGNORE_NAMES = setOf(
            "license", "license.txt", "copying", "notice", "changelog", "changelog.txt",
            "requirements.txt", "robots.txt", "cmakelists.txt", "readme", "contributing.md",
            "security.md", "code_of_conduct.md",
        )
        private val FALLBACK_RAW_PATHS = listOf(
            "All_Configs_Sub.txt",
            "sub.txt",
            "all.txt",
            "configs.txt",
            "v2ray.txt",
            "sub/sub.txt",
            "sub/all.txt",
            "configs/all.txt",
            "README.md",
        )

        /**
         * DNS-level SSRF guard: rejects any hostname resolving to loopback, LAN, CGNAT,
         * link-local, multicast, or IPv4-mapped IPv6 addresses (including 127.0.0.1:10820).
         */
        private val SAFE_PUBLIC_DNS = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (SubParser.isPrivateOrLoopbackHost(hostname)) {
                    throw UnknownHostException("Blocked private or loopback host: $hostname")
                }
                val resolved = Dns.SYSTEM.lookup(hostname)
                if (resolved.isEmpty()) {
                    throw UnknownHostException("No DNS records for $hostname")
                }
                for (addr in resolved) {
                    if (SubParser.isPrivateOrLoopbackInetAddress(addr)) {
                        throw UnknownHostException("Blocked host $hostname resolving to private IP")
                    }
                }
                return resolved
            }
        }

        private val SAFE_URL_INTERCEPTOR = Interceptor { chain ->
            val req = chain.request()
            val url = req.url
            if (url.scheme != "http" && url.scheme != "https") {
                throw IOException("Blocked unsupported URL scheme: ${url.scheme}")
            }
            if (SubParser.isPrivateOrLoopbackHost(url.host)) {
                throw IOException("Blocked private or loopback URL host: ${url.host}")
            }
            chain.proceed(req)
        }

        fun isSafePublicHttpUrl(rawUrl: String): Boolean {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            if (scheme != "http" && scheme != "https") return false
            return !SubParser.isPrivateOrLoopbackHost(host)
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(SAFE_PUBLIC_DNS)
            .addNetworkInterceptor(SAFE_URL_INTERCEPTOR)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        fun toRawGitHubBlobUrl(url: String): String {
            val cleaned = url.trim().substringBefore("#")
            if ("github.com/" in cleaned && "/blob/" in cleaned) {
                return cleaned
                    .replace(Regex("^https?://github\\.com/", RegexOption.IGNORE_CASE), "https://raw.githubusercontent.com/")
                    .replace("/blob/", "/")
            }
            return cleaned
        }

        fun matchGitHubRepo(url: String): Pair<String, String>? {
            val ref = parseGitHubRepoRef(url) ?: return null
            return ref.owner to ref.repo
        }

        fun parseGitHubRepoRef(url: String): GitHubRepoRef? {
            val trimmed = url.trim()
            if (trimmed.contains("/blob/", ignoreCase = true)) return null
            val m = GH_REPO_REGEX.matchEntire(trimmed) ?: return null
            val owner = m.groupValues[1]
            val repo = m.groupValues[2].removeSuffix(".git")
            val branch = m.groupValues.getOrNull(3)?.takeIf { it.isNotEmpty() }
            val subPath = m.groupValues.getOrNull(4)?.trim('/') ?: ""
            if (owner.equals("orgs", ignoreCase = true) || repo.equals("issues", ignoreCase = true)) {
                return null
            }
            return GitHubRepoRef(owner = owner, repo = repo, branch = branch, subPath = subPath)
        }

        fun selectRepoTxtUrls(entries: List<Pair<String, String>>): List<String> {
            if (entries.isEmpty()) return emptyList()
            val allPlain = entries.firstOrNull { (path, _) ->
                val name = path.substringAfterLast('/')
                name.equals("All_Configs_Sub.txt", ignoreCase = true)
            }
            if (allPlain != null) {
                return listOf(allPlain.second)
            }

            val unionPlain = entries.firstOrNull { (path, _) ->
                val name = path.substringAfterLast('/').lowercase()
                (name.startsWith("all_configs") || name.startsWith("all_sub") || name == "all.txt" || name == "all") &&
                    !name.contains("base64")
            }
            if (unionPlain != null) {
                return listOf(unionPlain.second)
            }

            val filtered = entries.filter { (path, _) ->
                val name = path.substringAfterLast('/').lowercase()
                if (name.startsWith(".") || name in IGNORE_NAMES) return@filter false
                if (name == "readme.md") return@filter false
                val ext = name.substringAfterLast('.', "")
                if (ext.isNotEmpty() && ext in IGNORE_EXT) return@filter false
                if (ext.isEmpty()) {
                    name.contains("sub") || name.contains("config") || name.contains("v2ray") ||
                        name.contains("node") || name.contains("all") || name.contains("mix")
                } else {
                    ext in setOf("txt", "sub", "conf", "list", "raw")
                }
            }

            if (filtered.isEmpty()) return emptyList()
            val nonBase64 = filtered.filterNot { (path, _) ->
                path.substringAfterLast('/').contains("base64", ignoreCase = true)
            }
            val chosen = (nonBase64.ifEmpty { filtered }).sortedBy { (path, _) ->
                val n = path.substringAfterLast('/').lowercase()
                when {
                    n.contains("all") || n.contains("mix") -> 0
                    n.contains("sub") || n.contains("config") || n.contains("v2ray") -> 1
                    else -> 2
                }
            }
            return chosen.take(MAX_REPO_FILES).map { it.second }
        }
    }

    private suspend fun executeCancellable(req: Request): Response? =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.close()
                    }
                }
            })
        }

    private fun readBodyCapped(resp: Response): String {
        val body = resp.body ?: return ""
        val stream = body.byteStream()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (total < MAX_BODY_BYTES) {
            val read = stream.read(buf, 0, minOf(buf.size, MAX_BODY_BYTES - total))
            if (read <= 0) break
            out.write(buf, 0, read)
            total += read
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private suspend fun fetchRawText(url: String): String? {
        if (!isSafePublicHttpUrl(url)) return null
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "ArminNg/1.3.3")
            .build()
        val resp = executeCancellable(req) ?: return null
        return resp.use {
            if (!it.isSuccessful) null else readBodyCapped(it)
        }
    }

    private suspend fun resolveGitHubRepo(
        ref: GitHubRepoRef,
        onLog: (String, LogLevel) -> Unit,
    ): List<String> {
        val resolved = LinkedHashSet<String>()
        onLog("Inspecting GitHub repo ${ref.owner}/${ref.repo}${if (ref.subPath.isNotEmpty()) "/${ref.subPath}" else ""}", LogLevel.INFO)

        var branch = ref.branch
        var apiRateLimited = false
        if (branch == null) {
            val metaReq = Request.Builder()
                .url("https://api.github.com/repos/${ref.owner}/${ref.repo}")
                .header("User-Agent", "ArminNg/1.3.3")
                .header("Accept", "application/vnd.github+json")
                .build()
            val metaResp = executeCancellable(metaReq)
            if (metaResp != null) {
                metaResp.use {
                    when {
                        it.isSuccessful -> {
                            val obj = runCatching { JSONObject(readBodyCapped(it)) }.getOrNull()
                            branch = obj?.optString("default_branch", "")?.takeIf { b -> b.isNotEmpty() }
                        }
                        it.code == 403 || it.code == 429 -> {
                            apiRateLimited = true
                            onLog("GitHub API rate-limited (${it.code}); using raw fallback", LogLevel.WARN)
                        }
                    }
                }
            }
        }

        val treeEntries = ArrayList<Pair<String, String>>()
        val candidateBranches = if (branch != null) listOf(branch!!) else listOf("main", "master")
        var readmeUrl: String? = null
        var usedBranch = candidateBranches.first()

        if (!apiRateLimited) {
            for (br in candidateBranches) {
                val treeUrl = "https://api.github.com/repos/${ref.owner}/${ref.repo}/git/trees/$br?recursive=1"
                val treeReq = Request.Builder()
                    .url(treeUrl)
                    .header("User-Agent", "ArminNg/1.3.3")
                    .header("Accept", "application/vnd.github+json")
                    .build()
                val treeResp = executeCancellable(treeReq) ?: continue
                val ok = treeResp.use {
                    when {
                        it.isSuccessful -> {
                            usedBranch = br
                            val root = runCatching { JSONObject(readBodyCapped(it)) }.getOrNull()
                            val arr: JSONArray? = root?.optJSONArray("tree")
                            if (arr != null) {
                                val prefix = if (ref.subPath.isNotEmpty()) "${ref.subPath}/" else ""
                                for (i in 0 until arr.length()) {
                                    val item = arr.optJSONObject(i) ?: continue
                                    if (item.optString("type") != "blob") continue
                                    val path = item.optString("path", "")
                                    if (path.isEmpty()) continue
                                    if (prefix.isNotEmpty() && !path.startsWith(prefix, ignoreCase = true)) continue
                                    val rawUrl = "https://raw.githubusercontent.com/${ref.owner}/${ref.repo}/$br/$path"
                                    if (path.equals("README.md", ignoreCase = true) ||
                                        (prefix.isNotEmpty() && path.equals("${prefix}README.md", ignoreCase = true))
                                    ) {
                                        readmeUrl = rawUrl
                                    } else {
                                        treeEntries.add(path to rawUrl)
                                    }
                                }
                            }
                            true
                        }
                        it.code == 403 || it.code == 429 -> {
                            apiRateLimited = true
                            onLog("GitHub API rate-limited (${it.code}); using raw fallback", LogLevel.WARN)
                            false
                        }
                        else -> false
                    }
                }
                if (ok || apiRateLimited) break
            }
        }

        if (treeEntries.isNotEmpty()) {
            val chosen = selectRepoTxtUrls(treeEntries)
            resolved.addAll(chosen)
            onLog("Selected ${chosen.size}/${treeEntries.size} sources from ${ref.repo} ($usedBranch)", LogLevel.OK)
        }

        if (resolved.isEmpty()) {
            val basePrefix = if (ref.subPath.isNotEmpty()) "${ref.subPath}/" else ""
            if (readmeUrl != null) {
                val md = fetchRawText(readmeUrl!!)
                if (!md.isNullOrBlank()) {
                    if (SubParser.extractConfigLines(md).isNotEmpty()) {
                        resolved.add(readmeUrl!!)
                    }
                    resolved.addAll(SubParser.extractSubUrlsFromMarkdown(md).filter { isSafePublicHttpUrl(it) })
                }
            }
            if (resolved.isEmpty()) {
                for (br in candidateBranches) {
                    for (rel in FALLBACK_RAW_PATHS) {
                        val candidate = "https://raw.githubusercontent.com/${ref.owner}/${ref.repo}/$br/$basePrefix$rel"
                        val text = fetchRawText(candidate) ?: continue
                        if (rel.equals("README.md", ignoreCase = true)) {
                            if (SubParser.extractConfigLines(text).isNotEmpty()) {
                                resolved.add(candidate)
                            }
                            resolved.addAll(SubParser.extractSubUrlsFromMarkdown(text).filter { isSafePublicHttpUrl(it) })
                        } else if (SubParser.extractConfigLines(text).isNotEmpty()) {
                            resolved.add(candidate)
                        }
                        if (resolved.isNotEmpty()) break
                    }
                    if (resolved.isNotEmpty()) break
                }
            }
            if (resolved.isNotEmpty()) {
                onLog("Found ${resolved.size} source(s) from ${ref.repo} via raw/README fallback", LogLevel.OK)
            } else {
                onLog("No config files found in ${ref.owner}/${ref.repo}", LogLevel.WARN)
            }
        }

        return resolved.toList()
    }

    suspend fun normalizeSubUrls(
        rawLinks: List<String>,
        onLog: (String, LogLevel) -> Unit,
    ): List<String> = withContext(Dispatchers.IO) {
        val resolved = LinkedHashSet<String>()
        for (raw in rawLinks) {
            val url = raw.trim()
            if (url.isEmpty() || url.startsWith("#")) continue
            if (!isSafePublicHttpUrl(url)) {
                onLog("Blocked non-HTTP or private/local source: $url", LogLevel.WARN)
                continue
            }
            if ("github.com/" in url && "/blob/" in url) {
                resolved.add(toRawGitHubBlobUrl(url))
                continue
            }
            val repoRef = parseGitHubRepoRef(url)
            if (repoRef != null) {
                runCatching {
                    resolved.addAll(resolveGitHubRepo(repoRef, onLog))
                }.onFailure { e ->
                    onLog("GitHub error (${repoRef.owner}/${repoRef.repo}): ${e.message ?: e.javaClass.simpleName}", LogLevel.WARN)
                }
                continue
            }
            resolved.add(url)
        }
        resolved.toList()
    }

    suspend fun fetchPrivateSubscription(url: String): PrivateSubFetchResult = withContext(Dispatchers.IO) {
        val rawInput = url.trim()
        val urlFragmentName = rawInput.substringAfter("#", "").takeIf { rawInput.contains("#") && it.isNotBlank() }
            ?.let { runCatching { java.net.URLDecoder.decode(it, Charsets.UTF_8.name()) }.getOrDefault(it).trim() }
        val cleaned = rawInput.substringBefore("#").trim()
        if (!cleaned.startsWith("https://", ignoreCase = true) &&
            !cleaned.startsWith("http://", ignoreCase = true)
        ) {
            return@withContext PrivateSubFetchResult(emptyList(), null, urlFragmentName, "URL must start with http:// or https://")
        }
        if (!isSafePublicHttpUrl(cleaned)) {
            return@withContext PrivateSubFetchResult(emptyList(), null, urlFragmentName, "Blocked private or loopback subscription URL")
        }

        val userAgents = listOf("v2rayNG/1.9.34", "HiddifyNext/2.0.5", "ArminNg/1.3.3")
        var bestUserInfo: SubscriptionUserInfo? = null
        var bestTitle: String? = urlFragmentName
        var lastError = ""
        var lastBodyHint = ""

        for (ua in userAgents) {
            try {
                val req = Request.Builder()
                    .url(cleaned)
                    .header("User-Agent", ua)
                    .header("Accept", "*/*")
                    .build()
                val resp = executeCancellable(req)
                if (resp == null) {
                    lastError = "Network timeout / unreachable"
                    continue
                }
                val result = resp.use { r ->
                    if (!r.isSuccessful) {
                        lastError = "HTTP ${r.code}"
                        return@use null to (r.code == 403 || r.code == 406 || r.code == 400)
                    }
                    val hdrUserInfo = parseSubscriptionUserInfo(r.header("Subscription-Userinfo"))
                    val hdrTitle = parseProfileTitle(r.header("Profile-Title"))
                    val content = readBodyCapped(r)
                    if (hdrUserInfo != null && bestUserInfo == null) bestUserInfo = hdrUserInfo
                    if (!hdrTitle.isNullOrBlank()) bestTitle = hdrTitle
                    if (bestUserInfo == null) {
                        bestUserInfo = parseUserInfoFromBody(content)
                    }
                    if (bestTitle.isNullOrBlank() || bestTitle == urlFragmentName) {
                        parseProfileTitleFromBody(content)?.let { bestTitle = it }
                    }
                    val configs = if (content.isBlank()) emptyList() else SubParser.extractConfigLines(content)
                    if (configs.isNotEmpty()) {
                        PrivateSubFetchResult(configs, bestUserInfo, bestTitle, "") to false
                    } else {
                        val sample = content.trim().lowercase()
                        lastBodyHint = when {
                            sample.isEmpty() -> "empty body"
                            sample.startsWith("<!doctype") || sample.startsWith("<html") || "<body" in sample.take(400) ->
                                "HTML page returned (${content.length} B)"
                            sample.startsWith("{") || sample.startsWith("[") ->
                                "JSON without supported nodes (${content.length} B)"
                            "proxies:" in sample ->
                                "YAML without supported nodes (${content.length} B)"
                            else -> "unsupported format (${content.length} B)"
                        }
                        null to true
                    }
                }
                if (result.first != null) return@withContext result.first!!
                if (!result.second) break
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }

        val finalError = when {
            lastBodyHint.isNotEmpty() -> "0 configs: $lastBodyHint"
            lastError.isNotEmpty() -> lastError
            else -> "0 configs found"
        }
        PrivateSubFetchResult(emptyList(), bestUserInfo, bestTitle, finalError)
    }

    suspend fun fetchConfigs(
        url: String,
        onLog: (String, LogLevel) -> Unit,
    ): List<String> = withContext(Dispatchers.IO) {
        if (!isSafePublicHttpUrl(url)) {
            onLog("Blocked private or non-HTTP URL: $url", LogLevel.WARN)
            return@withContext emptyList()
        }
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "ArminNg/1.3.3")
                .build()
            val resp = executeCancellable(req) ?: run {
                onLog("Timeout/network error: $url", LogLevel.WARN)
                return@withContext emptyList()
            }
            resp.use {
                if (!it.isSuccessful) {
                    onLog("HTTP ${it.code} fetching $url", LogLevel.WARN)
                    return@withContext emptyList()
                }
                val content = readBodyCapped(it)
                if (content.isBlank()) return@withContext emptyList()
                SubParser.extractConfigLines(content)
            }
        } catch (e: Exception) {
            onLog("Fetch failed ($url): ${e.message ?: e.javaClass.simpleName}", LogLevel.WARN)
            emptyList()
        }
    }
}

fun parseSubscriptionUserInfo(header: String?): SubscriptionUserInfo? {
    val raw = header?.trim().orEmpty()
    if (raw.isEmpty()) return null
    var upload = 0L
    var download = 0L
    var total = 0L
    var expire = 0L
    var foundAny = false
    raw.split(';').forEach { part ->
        val kv = part.split('=', limit = 2)
        if (kv.size != 2) return@forEach
        val key = kv[0].trim().lowercase()
        val num = kv[1].trim().toDoubleOrNull()?.toLong() ?: kv[1].trim().toLongOrNull() ?: return@forEach
        when (key) {
            "upload" -> { upload = num.coerceAtLeast(0L); foundAny = true }
            "download" -> { download = num.coerceAtLeast(0L); foundAny = true }
            "total" -> { total = num.coerceAtLeast(0L); foundAny = true }
            "expire" -> { expire = num.coerceAtLeast(0L); foundAny = true }
        }
    }
    return if (foundAny) SubscriptionUserInfo(upload, download, total, expire) else null
}

fun parseProfileTitle(header: String?): String? {
    val raw = header?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val decoded = if (raw.startsWith("base64:", ignoreCase = true)) {
        SubParser.safeBase64Decode(raw.substring(7)).trim()
    } else {
        raw
    }
    return decoded.take(60).takeIf { it.isNotEmpty() }
}

fun parseUserInfoFromBody(body: String): SubscriptionUserInfo? {
    if (body.isBlank()) return null
    val head = body.lineSequence().take(15).joinToString("\n")
    val match = Regex("upload\\s*=\\s*\\d+[^\\r\\n]*", RegexOption.IGNORE_CASE).find(head) ?: return null
    return parseSubscriptionUserInfo(match.value.removePrefix("#").trim())
}

fun parseProfileTitleFromBody(body: String): String? {
    if (body.isBlank()) return null
    for (rawLine in body.lineSequence().take(15)) {
        val line = rawLine.trim().removePrefix("#").removePrefix("//").trim()
        if (line.startsWith("profile-title:", ignoreCase = true)) {
            val value = line.substringAfter(":", "").trim()
            parseProfileTitle(value)?.let { return it }
        }
    }
    return null
}