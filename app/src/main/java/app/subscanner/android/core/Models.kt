package app.subscanner.android.core

enum class ScanStage {
    IDLE,
    FETCH,
    TCP,
    XRAY,
    DONE,
    STOPPED,
    ERROR,
}

enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM,
}

enum class AppLanguage {
    EN,
    FA,
}

enum class AccentPreset {
    MATERIAL_YOU,
    BLUE,
    EMERALD,
    VIOLET,
    ROSE,
    AMBER,
    CYAN,
    MONOCHROME,
}

data class NodeDetails(
    val protocol: String,
    val host: String,
    val port: Int,
    val secret: String = "",
    val uuid: String = "",
    val alterId: Int = 0,
    val cipher: String = "auto",
    val method: String = "",
    val password: String = "",
    val net: String = "tcp",
    val headerType: String = "none",
    val security: String = "none",
    val sni: String = "",
    val hostHeader: String = "",
    val path: String = "/",
    val fp: String = "chrome",
    val alpn: String = "",
    val pbk: String = "",
    val sid: String = "",
    val spx: String = "",
    val flow: String = "",
    val encryption: String = "none",
    val mode: String = "",
    val serviceName: String = "",
    val pcs: String = "",
    val vcn: String = "",
    val obfs: String = "",
    val obfsPassword: String = "",
    val portHopping: String = "",
    /** Username for protocols with a user/pass pair (TUIC uses uuid+password; Mieru/SOCKS use this). */
    val username: String = "",
    /** TLS certificate verification opt-out carried by the config itself (skip-cert-verify / insecure=1). */
    val skipCertVerify: Boolean = false,
    /**
     * Protocol-specific fields that do not fit the shared shape above
     * (WireGuard keys, TUIC congestion, SSR protocol/obfs params, Mieru
     * transport, AnyTLS idle-session, ...). Keys are the mihomo/Clash
     * field names; values are strings, parsed by MihomoConfigBuilder.
     * Part of dedup identity: different extras = different node.
     */
    val extras: Map<String, String> = emptyMap(),
) {
    /**
     * Identity of the *behavior* of this node: every field that changes how
     * the tunnel is built. Two configs differing only in e.g. ss method,
     * flow, Host header, gRPC serviceName, reality sid/spx, alpn, or hy2 obfs
     * are different nodes and must not deduplicate into one. Display-only data
     * (remark) is not part of [NodeDetails], so it never splits a key.
     */
    fun dedupKey(): String {
        return listOf(
            protocol.lowercase(),
            host.lowercase(),
            port.toString(),
            uuid,
            secret,
            password,
            alterId.toString(),
            cipher.lowercase(),
            method.lowercase(),
            net.lowercase(),
            headerType.lowercase(),
            security.lowercase(),
            sni.lowercase(),
            hostHeader.lowercase(),
            path,
            fp.lowercase(),
            alpn.lowercase(),
            pbk,
            sid,
            spx,
            flow,
            encryption.lowercase(),
            mode.lowercase(),
            serviceName,
            pcs,
            vcn,
            obfs.lowercase(),
            obfsPassword,
            portHopping,
            username,
            skipCertVerify.toString(),
            extras.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" },
        ).joinToString("|")
    }
}

data class ParsedNode(
    val rawConfig: String,
    val details: NodeDetails,
    val ip: String = "",
    val tcpPingMs: Int = 0,
)

data class VerifiedNode(
    val rawConfig: String,
    val details: NodeDetails,
    /** Displayed delay: median warm HTTPS TTFB through the tunnel. */
    val pingMs: Int,
    val exitIp: String,
    val country: String,
    val countryCode: String,
    /**
     * Selection/ranking metric: best (minimum) warm TTFB sample. The latency
     * floor correlates with real connection speed better than the median,
     * which penalizes jittery-but-fast exits; the UI still displays the
     * honest median ([pingMs]).
     */
    val rankMs: Int = pingMs,
)

data class CountryGroup(
    val code: String,
    val country: String,
    val items: List<VerifiedNode>,
) {
    val count: Int get() = items.size
    val bestPingMs: Int get() = items.minOfOrNull { it.pingMs } ?: 0
    val avgPingMs: Int get() = if (items.isEmpty()) 0 else items.sumOf { it.pingMs } / items.size
}

enum class RoutingMode {
    GLOBAL,
    BYPASS_LAN,
    BYPASS_IRAN,
}

enum class DnsPreset(val label: String, val dohUrl: String, val ip: String, val ipv6: String) {
    CLOUDFLARE("1.1.1.1", "https://1.1.1.1/dns-query", "1.1.1.1", "2606:4700:4700::1111"),
    GOOGLE("8.8.8.8", "https://8.8.8.8/dns-query", "8.8.8.8", "2001:4860:4860::8888"),
    QUAD9("9.9.9.9", "https://9.9.9.9/dns-query", "9.9.9.9", "2620:fe::fe"),
    ADGUARD("AdGuard", "https://94.140.14.14/dns-query", "94.140.14.14", "2a10:50c0::ad1:ff"),
}

enum class SplitTunnelMode {
    BYPASS,
    ALLOW_ONLY,
}

enum class VpnEngine {
    XRAY,
    FIREFOX,
    /** mihomo core (MetaCubeX) as a third, node-based engine. */
    MIHOMO,
}

/**
 * How the displayed tunnel delay is sampled (Veloce-style delay polish):
 * [WARM] = median warm HTTPS TTFB on the established connection (default,
 * the honest typical delay); [COLD] = the very first request's TTFB, which
 * includes GeoIP lookup time and reads higher but matches a cold page load.
 */
/** How often entering the app refreshes subscription contents.
 *  Scanning existing configs is always automatic on entry and is not
 *  controlled by this interval. Default DAILY; configurable in VPN
 *  settings. */
enum class SubAutoUpdateInterval(val intervalMs: Long) {
    EVERY_ENTRY(0L),
    HOURLY(1L * 60L * 60L * 1000L),
    EVERY_3H(3L * 60L * 60L * 1000L),
    EVERY_6H(6L * 60L * 60L * 1000L),
    EVERY_12H(12L * 60L * 60L * 1000L),
    DAILY(24L * 60L * 60L * 1000L),
}

enum class DelayTestMode {
    WARM,
    COLD,
}

/**
 * What the displayed delay measures: [HTTPS] = through-tunnel HTTPS TTFB
 * (default); [TCP] = direct TCP connect time to the node host:port. Exit
 * IP/country verification always runs through the tunnel either way — only
 * the reported delay source changes. Hysteria2 (UDP) always reports HTTPS.
 */
enum class DelayTestType {
    HTTPS,
    TCP,
}

data class ScanSettings(
    val concurrency: Int = 100,
    val timeoutSec: Int = 3,
    val autoIntervalMin: Int = 0, // 0 = single run (off)
    val allowInsecureTls: Boolean = false, // Deprecated in Xray v26+; retained for backup compatibility
    val skipPrivateHosts: Boolean = true,
    // 1.2.3: OFF by default — auto-switching changed the exit IP without
    // the user asking; opt-in via Settings «تعویض خودکار کانفیگ».
    val autoFailover: Boolean = false,
    val vpnEngine: VpnEngine = VpnEngine.XRAY,
    val routingMode: RoutingMode = RoutingMode.BYPASS_LAN,
    val dnsPreset: DnsPreset = DnsPreset.CLOUDFLARE,
    val customDohUrl: String = "",
    val bypassDomains: String = "",
    // 1.2.7: MTU 1400 + QUIC blocked by default — 1500/QUIC-over-TCP
    // stalled Instagram media on some Wi-Fi paths despite good ping.
    val vpnMtu: Int = 1400,
    val blockQuic: Boolean = true,
    val tlsFragment: Boolean = false,
    val enableLocalProxy: Boolean = false,
    val idleDisconnectMin: Int = 0, // 0 = off
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.BYPASS,
    val splitTunnelPackages: Set<String> = emptySet(),
    val themeMode: ThemeMode = ThemeMode.DARK,
    val accentPreset: AccentPreset = AccentPreset.MATERIAL_YOU,
    val language: AppLanguage = AppLanguage.FA,
    // Delay-test polish: warm/cold sampling, HTTPS vs TCP delay source,
    // and how many pinned/imported configs are probed per batch.
    val delayTestMode: DelayTestMode = DelayTestMode.WARM,
    val delayTestType: DelayTestType = DelayTestType.HTTPS,
    val batchTestConcurrency: Int = 32,
    val subAutoUpdateInterval: SubAutoUpdateInterval = SubAutoUpdateInterval.DAILY,
) {
    /** Clamps every ranged field; the single place ranges are enforced. */
    fun normalized(): ScanSettings = copy(
        concurrency = concurrency.coerceIn(20, 160),
        timeoutSec = timeoutSec.coerceIn(2, 12),
        autoIntervalMin = autoIntervalMin.coerceIn(0, 60),
        vpnMtu = vpnMtu.coerceIn(1280, 1500),
        idleDisconnectMin = idleDisconnectMin.coerceIn(0, 120),
        batchTestConcurrency = batchTestConcurrency.coerceIn(1, 32),
    )
}

data class PinnedNode(
    val id: String,
    val rawConfig: String,
    val remark: String,
    val protocol: String,
    val net: String,
    val country: String,
    val countryCode: String,
    val exitIp: String,
    val lastPingMs: Int,
    val pinnedAt: String,
) {
    fun toVerifiedNode(): VerifiedNode? {
        val details = SubParser.parseConfig(rawConfig) ?: return null
        return VerifiedNode(
            rawConfig = rawConfig,
            details = details,
            pingMs = lastPingMs.coerceAtLeast(1),
            exitIp = exitIp,
            country = country,
            countryCode = countryCode,
        )
    }
}

enum class VpnStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

data class VpnUiState(
    val status: VpnStatus = VpnStatus.DISCONNECTED,
    /**
     * Engine actually running the tunnel. Protocol strings cannot tell
     * Xray and mihomo nodes apart (both carry vless/trojan/...), so the
     * active engine is tracked explicitly; null when disconnected.
     */
    val activeEngine: VpnEngine? = null,
    val activeNode: VerifiedNode? = null,
    val pingMs: Int = 0,
    val isTestingPing: Boolean = false,
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val rxBytesPerSec: Long = 0L,
    val txBytesPerSec: Long = 0L,
    val rxHistory: List<Long> = emptyList(),
    val txHistory: List<Long> = emptyList(),
    val connectedSinceMs: Long = 0L,
    val failoverCount: Int = 0,
    val errorMessage: String = "",
    /** Real through-tunnel speed test, shown beside [pingMs]. */
    val speedPhase: SpeedTestPhase = SpeedTestPhase.IDLE,
    val downloadMbps: Double = 0.0,
    val uploadMbps: Double = 0.0,
    val speedTestBytes: Long = 0L,
    val speedTestedAtMs: Long = 0L,
    val speedError: String = "",
)

data class LogEntry(
    val timestamp: String,
    val message: String,
    val level: LogLevel = LogLevel.INFO,
)

enum class LogLevel {
    INFO,
    OK,
    WARN,
    ERR,
}

data class ImportedTextSource(
    val id: String,
    val fileName: String,
    val filePath: String,
    val configCount: Int,
    val addedAt: String,
    /**
     * Configs read from the imported .txt file (the file on disk stays the
     * source of truth; this is loaded from it). Lets a txt import behave
     * exactly like a pasted/private sub: merged into country lists with a tag, ping on entry.
     */
    val cachedConfigs: List<String> = emptyList(),
    /** User-chosen name (Armin, 2026-12-27); blank = use [fileName]. */
    val customName: String = "",
    /** "txt" for imported files, "paste" for pasted configs. */
    val origin: String = "txt",
) {
    val displayName: String get() = customName.ifBlank { fileName }
    val isPastedSection: Boolean get() = id == PASTED_SOURCE_ID
}

/** Stable id of the single «Pasted» section (all manual pastes). */
const val PASTED_SOURCE_ID = "pasted-configs"

/**
 * Merges every paste-created source into ONE «Pasted» section
 * (Armin, 1.5.0: each paste used to open a new sub-like section).
 * Configs are unioned in order, deduplicated; txt imports and their
 * order are untouched. Returns the new list plus the sources that
 * were folded away (their files can be deleted by the caller).
 * Pure and unit-tested; safe to run on every load (idempotent).
 */
fun mergePastedSources(
    files: List<ImportedTextSource>,
): Pair<List<ImportedTextSource>, List<ImportedTextSource>> {
    val pasted = files.filter { it.origin == "paste" }
    if (pasted.isEmpty()) return files to emptyList()
    if (pasted.size == 1 && pasted.single().id == PASTED_SOURCE_ID) {
        return files to emptyList()
    }
    val mergedConfigs = LinkedHashSet<String>()
    for (src in pasted) mergedConfigs.addAll(src.cachedConfigs)
    val first = pasted.first()
    val merged = first.copy(
        id = PASTED_SOURCE_ID,
        fileName = "Pasted configs",
        configCount = mergedConfigs.size,
        cachedConfigs = mergedConfigs.toList(),
        customName = pasted.firstOrNull { it.customName.isNotBlank() }
            ?.customName ?: "",
        origin = "paste",
    )
    val out = ArrayList<ImportedTextSource>(files.size)
    var placed = false
    for (src in files) {
        if (src.origin == "paste") {
            if (!placed) {
                out += merged
                placed = true
            }
        } else {
            out += src
        }
    }
    return out to pasted
}

data class PrivateSub(
    val id: String,
    val name: String,
    val url: String,
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireEpochSec: Long = 0L,
    val lastRefreshedAt: String = "",
    val configCount: Int = 0,
    val cachedConfigs: List<String> = emptyList(),
    val lastError: String = "",
    /** True once the user renamed the sub; refresh must never overwrite it. */
    val nameCustomized: Boolean = false,
) {
    val usedBytes: Long get() = (uploadBytes + downloadBytes).coerceAtLeast(0L)
    val isUnlimited: Boolean get() = totalBytes <= 0L
    val remainingBytes: Long get() = if (isUnlimited) 0L else (totalBytes - usedBytes).coerceAtLeast(0L)
    val usageFraction: Float
        get() = if (isUnlimited) 0f else (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    fun daysLeft(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Int? {
        if (expireEpochSec <= 0L) return null
        val diff = expireEpochSec - nowEpochSec
        return if (diff <= 0L) 0 else ((diff + 86399L) / 86400L).toInt()
    }
    fun isExpired(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Boolean =
        expireEpochSec > 0L && nowEpochSec >= expireEpochSec
}

data class ScanUiState(
    val isRunning: Boolean = false,
    val stage: ScanStage = ScanStage.IDLE,
    val progress: Float = 0f, // 0f..1f
    val totalParsed: Int = 0,
    val checkedPrecheck: Int = 0,
    val tcpReachable: Int = 0,
    val xrayChecked: Int = 0,
    val countries: List<CountryGroup> = emptyList(),
    val pinnedNodes: List<PinnedNode> = emptyList(),
    val probingPinnedIds: Set<String> = emptySet(),
    val logs: List<LogEntry> = emptyList(),
    val linksText: String = "",
    val privateSubs: List<PrivateSub> = emptyList(),
    val refreshingSubIds: Set<String> = emptySet(),
    val probingSubIds: Set<String> = emptySet(),
    val privateSubNodeResults: Map<String, Map<String, VerifiedNode>> = emptyMap(),
    val importedFiles: List<ImportedTextSource> = emptyList(),
    val xrayVersion: String = "bundled",
    val lastUpdatedAt: String = "",
    val settings: ScanSettings = ScanSettings(),
) {
    /**
     * Node key -> owning source name (personal sub / imported .txt).
     * Sub configs live in the normal country lists like every other
     * config, carrying this tag so their origin stays visible
     * (Armin, 2026-12-27 — no expandable section under the sub card).
     */
    fun sourceTagsByNodeKey(): Map<String, String> {
        val tags = LinkedHashMap<String, String>()
        for (sub in privateSubs) {
            val label = sub.name.ifBlank { sub.url }
            for (key in privateSubNodeResults[sub.id].orEmpty().keys) {
                if (key !in tags) tags[key] = label
            }
        }
        for (file in importedFiles) {
            for (key in privateSubNodeResults[file.id].orEmpty().keys) {
                if (key !in tags) tags[key] = file.displayName
            }
        }
        return tags
    }

    /**
     * Scan country groups with verified personal-sub / txt configs merged
     * in by country, deduplicated by node key and sorted like the rest.
     */
    fun mergedCountries(): List<CountryGroup> {
        val byKey = LinkedHashMap<String, VerifiedNode>()
        for (group in countries) {
            for (node in group.items) byKey.putIfAbsent(node.details.dedupKey(), node)
        }
        val sourceIds = privateSubs.map { it.id } + importedFiles.map { it.id }
        for (id in sourceIds) {
            for (node in privateSubNodeResults[id].orEmpty().values) {
                if (node.pingMs > 0 && node.countryCode.isNotBlank()) {
                    byKey.putIfAbsent(node.details.dedupKey(), node)
                }
            }
        }
        return byKey.values
            .groupBy { it.countryCode }
            .map { (code, items) ->
                CountryGroup(
                    code = code,
                    country = items.first().country.ifBlank { code },
                    items = items.sortedBy { it.pingMs },
                )
            }
            .sortedBy { it.bestPingMs }
    }

    val workingCount: Int get() = countries.sumOf { it.count }
    val countryCount: Int get() = countries.size
    val bestPingMs: Int get() = countries.minOfOrNull { it.bestPingMs } ?: 0
}

/**
 * Maps verified scan results back to each owning source (private sub / imported file)
 * using normalized dedup keys so a single unified scan populates both Countries and
 * per-source stats without running a second duplicate probe queue.
 */
fun mapVerifiedNodesToSources(
    verifiedNodes: Iterable<VerifiedNode>,
    sourceKeysById: Map<String, Set<String>>,
): Map<String, Map<String, VerifiedNode>> {
    if (sourceKeysById.isEmpty()) return emptyMap()
    val ownersByKey = HashMap<String, MutableList<String>>()
    for ((sourceId, keys) in sourceKeysById) {
        if (keys.isEmpty()) continue
        for (k in keys) {
            ownersByKey.getOrPut(k) { ArrayList(1) }.add(sourceId)
        }
    }
    if (ownersByKey.isEmpty()) return emptyMap()
    val buckets = LinkedHashMap<String, LinkedHashMap<String, VerifiedNode>>()
    for (node in verifiedNodes) {
        if (node.pingMs <= 0) continue
        val key = node.details.dedupKey()
        val owners = ownersByKey[key] ?: continue
        for (sourceId in owners) {
            val map = buckets.getOrPut(sourceId) { LinkedHashMap() }
            val prev = map[key]
            if (prev == null || node.pingMs < prev.pingMs) {
                map[key] = node
            }
        }
    }
    return buckets
}

/**
 * The ONLY subscription preloaded on a fresh install (Armin, 2026-12-27).
 * Existing users keep whatever they saved; see [migrateDefaultLinks].
 */
val DEFAULT_LINKS: String =
    "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/iran/configs_base64.txt"

/** Pre-1.1.4 factory defaults, kept only to recognize untouched installs. */
val OLD_DEFAULT_LINKS: String = listOf(
    "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub7.txt",
    "https://github.com/barry-far/v2ray-config",
).joinToString("\n")

/**
 * If the saved links are exactly the old factory defaults (user never edited
 * them), swap in the new single default. Any user-edited list is returned
 * untouched, so nobody's own subscriptions are wiped by the update.
 */
fun migrateDefaultLinks(saved: String): String {
    val normalized = saved.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    return if (normalized == OLD_DEFAULT_LINKS) DEFAULT_LINKS else saved
}

/** Display name for a sub migrated from a legacy scan link. */
fun subNameForUrl(url: String): String {
    val clean = url.substringBefore("#").trim()
    if (clean.equals(DEFAULT_LINKS, ignoreCase = true)) return "0xRadikal · ایران"
    val frag = url.substringAfter("#", "").takeIf { url.contains("#") && it.isNotBlank() }
        ?.let { runCatching { java.net.URLDecoder.decode(it, Charsets.UTF_8.name()) }.getOrDefault(it).trim() }
    if (!frag.isNullOrBlank()) return frag.take(40)
    val repo = Regex("""^https?://github\.com/([^/\s?#]+)/([^/\s?#]+?)(?:\.git)?(?:/.*)?$""", RegexOption.IGNORE_CASE)
        .find(clean)
    if (repo != null) return "${repo.groupValues[1]}/${repo.groupValues[2]}"
    val path = clean.substringAfter("://", clean).substringBefore("?")
    val host = path.substringBefore("/")
    val last = path.substringAfterLast("/").substringBefore(".")
        .replace(Regex("[_\\-]+"), " ").trim()
    return (last.takeIf { it.length >= 3 } ?: host).take(40).ifBlank { clean.take(40) }
}

/**
 * 1.1.7 (Armin, 2026-12-27): scan links are gone — everything is a sub.
 * Each legacy scan-link URL becomes a [PrivateSub] (skipping URLs that
 * already are subs), so the default sub and every user link keep working
 * as tappable, renamable sub rows covered by the global scan.
 */
fun migrateScanLinksToSubs(linksText: String, existing: List<PrivateSub>): List<PrivateSub> {
    val existingUrls = existing.map { it.url.lowercase() }.toSet()
    val seen = HashSet<String>()
    val out = ArrayList<PrivateSub>()
    for (line in linksText.lineSequence()) {
        val raw = line.trim()
        if (raw.isEmpty() || raw.startsWith("#")) continue
        val url = raw.substringBefore("#").trim()
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) continue
        val key = url.lowercase()
        if (key in existingUrls || !seen.add(key)) continue
        out.add(
            PrivateSub(
                id = java.util.UUID.randomUUID().toString(),
                name = subNameForUrl(raw),
                url = url,
                nameCustomized = true,
            ),
        )
    }
    return out
}