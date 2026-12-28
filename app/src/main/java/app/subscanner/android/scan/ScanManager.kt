package app.subscanner.android.scan

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.DelayTestMode
import app.subscanner.android.core.DelayTestType
import app.subscanner.android.core.ImportDetector
import app.subscanner.android.core.ImportKind
import app.subscanner.android.core.CountryGroup
import app.subscanner.android.core.DEFAULT_LINKS
import app.subscanner.android.core.ImportedTextSource
import app.subscanner.android.core.LogEntry
import app.subscanner.android.core.LogLevel
import app.subscanner.android.core.ParsedNode
import app.subscanner.android.core.ResultsExporter
import app.subscanner.android.core.ScanSettings
import app.subscanner.android.core.ScanStage
import app.subscanner.android.core.ScanUiState
import app.subscanner.android.core.SubFetcher
import app.subscanner.android.core.SubParser
import app.subscanner.android.core.ThemeMode
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.XrayEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Result of importing raw text (QR payload / paste) through [ScanManager.importRawText]. */
data class RawImportOutcome(
    val kind: ImportKind,
    val configCount: Int,
    val subscriptionCount: Int,
    val unsupportedReason: String? = null,
)

/** Result of importing a picked/shared file through [ScanManager.importTextFile]. */
data class FileImportOutcome(
    val source: ImportedTextSource? = null,
    val subscriptionCount: Int = 0,
    val kind: ImportKind = ImportKind.UNKNOWN,
    val unsupportedReason: String? = null,
)

object ScanManager {

    private const val PREFS_NAME = "subscanner_prefs"
    private const val KEY_LINKS = "links"
    private const val KEY_IMPORTED_FILES = "imported_files"
    private const val KEY_PRIVATE_SUBS = "private_subs"
    private const val KEY_CONCURRENCY = "concurrency"
    private const val KEY_TIMEOUT = "timeout_sec"
    private const val KEY_INTERVAL = "auto_interval_min"
    private const val KEY_ALLOW_INSECURE = "allow_insecure_tls"
    private const val KEY_SKIP_PRIVATE = "skip_private_hosts"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_ACCENT_PRESET = "accent_preset"
    private const val KEY_LANG = "language"
    private const val KEY_PERF_MIGRATED_V2 = "perf_migrated_v2"
    private const val KEY_PINNED_NODES = "pinned_nodes"
    private const val KEY_AUTO_FAILOVER = "auto_failover"
    private const val KEY_AUTO_FAILOVER_DEFAULT_OFF_V123 = "auto_failover_default_off_v123"
    private const val KEY_VPN_ENGINE = "vpn_engine"
    private const val KEY_SPLIT_PACKAGES = "split_tunnel_packages"
    private const val KEY_SPLIT_MODE = "split_tunnel_mode"
    private const val KEY_ROUTING_MODE = "routing_mode"
    private const val KEY_DNS_PRESET = "dns_preset"
    private const val KEY_CUSTOM_DOH = "custom_doh_url"
    private const val KEY_BYPASS_DOMAINS = "bypass_domains"
    private const val KEY_VPN_MTU = "vpn_mtu"
    private const val KEY_BLOCK_QUIC = "block_quic"
    private const val KEY_NET_TUNING_V127 = "net_tuning_v127"
    private const val KEY_TLS_FRAGMENT = "tls_fragment"
    private const val KEY_LOCAL_PROXY = "enable_local_proxy"
    private const val KEY_IDLE_DISCONNECT = "idle_disconnect_min"
    private const val KEY_DELAY_TEST_MODE = "delay_test_mode"
    private const val KEY_DELAY_TEST_TYPE = "delay_test_type"
    private const val KEY_BATCH_TEST_CONCURRENCY = "batch_test_concurrency"
    private const val MAX_LOGS = 260
    private const val MAX_IMPORT_BYTES = 6 * 1024 * 1024
    private const val TCP_TIMEOUT_MS = 950
    private const val XRAY_BATCH_SIZE = 100

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fetcher = SubFetcher()
    private val xrayEngine = XrayEngine()
    private val pinProbeEngine = XrayEngine()

    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state.asStateFlow()

    @Volatile
    private var scanJob: Job? = null

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var exportsDir: File? = null

    @Volatile
    private var importedDir: File? = null

    @Volatile
    private var lastScanFile: File? = null

    private val autoStartedOnLaunch = AtomicBoolean(false)

    @Volatile
    private var cancelRequested = false

    @Volatile
    private var appContext: Context? = null

    /**
     * Scan lifecycle lock + generation token. startScan/stopScan claim or
     * invalidate a generation atomically under [scanLock]; a finishing
     * scan only cleans up state/foreground-service/listeners when its
     * generation is still current, so a stopped scan's finally can never
     * clobber the scan that replaced it.
     */
    private val scanLock = Any()
    private val scanGeneration = AtomicInteger(0)
    private val initLock = Any()

    /** Per-source probe generations: stale probes never write results. */
    private val probeGenerations = ConcurrentHashMap<String, AtomicInteger>()

    /** Per-sub refresh generations: stale refreshes never overwrite newer. */
    private val refreshGenerations = ConcurrentHashMap<String, AtomicInteger>()

    private fun isScanActive(gen: Int): Boolean =
        !cancelRequested && gen == scanGeneration.get()

    /**
     * One-shot listeners for a scan generation (used by the "best config
     * automatically" flow). Each listener is invoked exactly once with
     * true only when its cycle finishes normally; stopping the scan or
     * having no sources reports false. Listeners are keyed by generation
     * so a finishing scan cannot consume a newer scan's listeners.
     */
    private val scanFinishedListeners = mutableListOf<Pair<Int, (Boolean) -> Unit>>()

    private fun notifyScanFinished(success: Boolean, gen: Int) {
        val listeners = synchronized(scanLock) {
            val mine = scanFinishedListeners.filter { it.first == gen }
            scanFinishedListeners.removeAll(mine)
            mine
        }
        listeners.forEach { (_, listener) -> runCatching { listener(success) } }
    }

    /**
     * Current wall-clock time as HH:mm:ss. A fresh [Calendar] per call:
     * SimpleDateFormat is not thread-safe and this is called from many
     * threads; java.time.DateTimeFormatter needs API 26+ (minSdk is 24,
     * no core-library desugaring), so it cannot be used here.
     */
    private fun nowTimeString(): String {
        val cal = Calendar.getInstance()
        return String.format(
            Locale.US, "%02d:%02d:%02d",
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE),
            cal.get(Calendar.SECOND),
        )
    }

    fun init(context: Context) {
        if (prefs != null) return
        synchronized(initLock) {
            if (prefs != null) return
            initInternal(context)
        }
    }

    private fun initInternal(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val p = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        exportsDir = File(appCtx.filesDir, "exports").apply { mkdirs() }
        val impDir = File(appCtx.filesDir, "imported_sources").apply { mkdirs() }
        importedDir = impDir
        lastScanFile = File(appCtx.filesDir, "last_scan_results.json")
        xrayEngine.init(appCtx.filesDir.absolutePath)
        pinProbeEngine.init(appCtx.filesDir.absolutePath)

        var initConcurrency = p.getInt(KEY_CONCURRENCY, 100)
        var initTimeout = p.getInt(KEY_TIMEOUT, 3)
        if (!p.getBoolean(KEY_PERF_MIGRATED_V2, false)) {
            if (initConcurrency <= 40) initConcurrency = 100
            if (initTimeout >= 5) initTimeout = 3
            p.edit()
                .putInt(KEY_CONCURRENCY, initConcurrency)
                .putInt(KEY_TIMEOUT, initTimeout)
                .putBoolean(KEY_PERF_MIGRATED_V2, true)
                .apply()
        }

        val savedSplit = p.getStringSet(KEY_SPLIT_PACKAGES, emptySet())?.toSet() ?: emptySet()
        val savedSplitMode = runCatching {
            app.subscanner.android.core.SplitTunnelMode.valueOf(
                p.getString(KEY_SPLIT_MODE, app.subscanner.android.core.SplitTunnelMode.BYPASS.name)
                    ?: app.subscanner.android.core.SplitTunnelMode.BYPASS.name,
            )
        }.getOrDefault(app.subscanner.android.core.SplitTunnelMode.BYPASS)
        val savedRouting = runCatching {
            app.subscanner.android.core.RoutingMode.valueOf(
                p.getString(KEY_ROUTING_MODE, app.subscanner.android.core.RoutingMode.BYPASS_LAN.name)
                    ?: app.subscanner.android.core.RoutingMode.BYPASS_LAN.name,
            )
        }.getOrDefault(app.subscanner.android.core.RoutingMode.BYPASS_LAN)
        val savedDns = runCatching {
            app.subscanner.android.core.DnsPreset.valueOf(
                p.getString(KEY_DNS_PRESET, app.subscanner.android.core.DnsPreset.CLOUDFLARE.name)
                    ?: app.subscanner.android.core.DnsPreset.CLOUDFLARE.name,
            )
        }.getOrDefault(app.subscanner.android.core.DnsPreset.CLOUDFLARE)

        val savedEngine = runCatching {
            app.subscanner.android.core.VpnEngine.valueOf(
                p.getString(KEY_VPN_ENGINE, app.subscanner.android.core.VpnEngine.XRAY.name)
                    ?: app.subscanner.android.core.VpnEngine.XRAY.name,
            )
        }.getOrDefault(app.subscanner.android.core.VpnEngine.XRAY)

        // 1.2.3 one-time migration: auto-failover used to default ON and
        // silently switched configs (changing the exit IP). Force it OFF
        // once for existing installs too; the user can re-enable it in
        // Settings («تعویض خودکار کانفیگ») and that choice then sticks.
        val savedAutoFailover = if (!p.getBoolean(KEY_AUTO_FAILOVER_DEFAULT_OFF_V123, false)) {
            p.edit()
                .putBoolean(KEY_AUTO_FAILOVER, false)
                .putBoolean(KEY_AUTO_FAILOVER_DEFAULT_OFF_V123, true)
                .apply()
            false
        } else {
            p.getBoolean(KEY_AUTO_FAILOVER, false)
        }

        // 1.2.7 one-time migration: QUIC blocking ON + MTU 1400 (only
        // if still at the untouched 1500) — QUIC-over-TCP + MTU 1500
        // stalled Instagram media on some Wi-Fi paths despite good
        // ping. The user's later Settings choices stick.
        val netTuningMigrated = p.getBoolean(KEY_NET_TUNING_V127, false)
        val savedBlockQuic = app.subscanner.android.core.NetworkTuningPolicy.migrateBlockQuic(
            alreadyMigrated = netTuningMigrated,
            saved = p.getBoolean(KEY_BLOCK_QUIC, true),
        )
        val savedMtu = app.subscanner.android.core.NetworkTuningPolicy.migrateMtu(
            alreadyMigrated = netTuningMigrated,
            savedMtu = p.getInt(KEY_VPN_MTU, app.subscanner.android.core.NetworkTuningPolicy.DEFAULT_MTU),
        )
        if (!netTuningMigrated) {
            p.edit()
                .putBoolean(KEY_BLOCK_QUIC, savedBlockQuic)
                .putInt(KEY_VPN_MTU, savedMtu)
                .putBoolean(KEY_NET_TUNING_V127, true)
                .apply()
        }

        val settings = ScanSettings(
            concurrency = initConcurrency.coerceIn(20, 160),
            timeoutSec = initTimeout.coerceIn(2, 12),
            autoIntervalMin = p.getInt(KEY_INTERVAL, 0).coerceIn(0, 60),
            allowInsecureTls = p.getBoolean(KEY_ALLOW_INSECURE, false),
            skipPrivateHosts = p.getBoolean(KEY_SKIP_PRIVATE, true),
            autoFailover = savedAutoFailover,
            vpnEngine = savedEngine,
            routingMode = savedRouting,
            dnsPreset = savedDns,
            customDohUrl = p.getString(KEY_CUSTOM_DOH, "") ?: "",
            bypassDomains = p.getString(KEY_BYPASS_DOMAINS, "") ?: "",
            vpnMtu = savedMtu.coerceIn(1280, 1500),
            blockQuic = savedBlockQuic,
            tlsFragment = p.getBoolean(KEY_TLS_FRAGMENT, false),
            enableLocalProxy = p.getBoolean(KEY_LOCAL_PROXY, false),
            idleDisconnectMin = p.getInt(KEY_IDLE_DISCONNECT, 0).coerceIn(0, 120),
            splitTunnelMode = savedSplitMode,
            splitTunnelPackages = savedSplit,
            themeMode = runCatching { ThemeMode.valueOf(p.getString(KEY_THEME, ThemeMode.DARK.name) ?: ThemeMode.DARK.name) }
                .getOrDefault(ThemeMode.DARK),
            accentPreset = runCatching {
                app.subscanner.android.core.AccentPreset.valueOf(
                    p.getString(KEY_ACCENT_PRESET, app.subscanner.android.core.AccentPreset.MATERIAL_YOU.name)
                        ?: app.subscanner.android.core.AccentPreset.MATERIAL_YOU.name,
                )
            }.getOrDefault(app.subscanner.android.core.AccentPreset.MATERIAL_YOU),
            language = runCatching { AppLanguage.valueOf(p.getString(KEY_LANG, AppLanguage.FA.name) ?: AppLanguage.FA.name) }
                .getOrDefault(AppLanguage.FA),
            delayTestMode = runCatching {
                DelayTestMode.valueOf(p.getString(KEY_DELAY_TEST_MODE, DelayTestMode.WARM.name) ?: DelayTestMode.WARM.name)
            }.getOrDefault(DelayTestMode.WARM),
            delayTestType = runCatching {
                DelayTestType.valueOf(p.getString(KEY_DELAY_TEST_TYPE, DelayTestType.HTTPS.name) ?: DelayTestType.HTTPS.name)
            }.getOrDefault(DelayTestType.HTTPS),
            batchTestConcurrency = p.getInt(KEY_BATCH_TEST_CONCURRENCY, 32),
        ).normalized()
        val savedLinks = app.subscanner.android.core.migrateDefaultLinks(
            app.subscanner.android.core.SecureStore.getStringAndMigrate(p, KEY_LINKS, DEFAULT_LINKS),
        )
        val loadedSubs = loadPrivateSubs(p)
        // 1.1.7: scan links are gone; every legacy link (incl. the
        // default) becomes a renamable sub row. Nothing is lost.
        val migratedSubs = app.subscanner.android.core.migrateScanLinksToSubs(savedLinks, loadedSubs)
        val privateSubs = loadedSubs + migratedSubs
        if (migratedSubs.isNotEmpty()) {
            savePrivateSubs(privateSubs)
            app.subscanner.android.core.SecureStore.putString(p, KEY_LINKS, "")
        }
        val imported = loadImportedFiles(p, impDir)
        val pinned = loadPinnedNodes(p)
        val cachedScan = lastScanFile?.let { ResultsExporter.loadLastScan(it) }
        val version = xrayEngine.getVersion()
        _state.update {
            it.copy(
                settings = settings,
                linksText = "",
                privateSubs = privateSubs,
                importedFiles = imported,
                pinnedNodes = pinned,
                countries = cachedScan?.countries ?: emptyList(),
                lastUpdatedAt = cachedScan?.lastUpdatedAt ?: "",
                totalParsed = cachedScan?.totalParsed ?: 0,
                tcpReachable = cachedScan?.tcpReachable ?: 0,
                xrayVersion = version,
            )
        }
        if (cachedScan != null && cachedScan.countries.isNotEmpty()) {
            val n = cachedScan.countries.sumOf { it.count }
            appendLog("Restored $n verified configs across ${cachedScan.countries.size} countries from last scan", LogLevel.INFO)
        }
    }

    fun logExternal(message: String, level: LogLevel = LogLevel.INFO) {
        appendLog(message, level)
    }

    fun addPinnedFromRawConfig(
        rawText: String,
        onProbed: ((app.subscanner.android.core.PinnedNode?) -> Unit)? = null,
    ): app.subscanner.android.core.PinnedNode? {
        val added = addMultiplePinnedFromRawConfig(rawText) { ok, _ ->
            if (onProbed != null) {
                val first = _state.value.pinnedNodes.firstOrNull { it.lastPingMs > 0 }
                onProbed(if (ok > 0) first else null)
            }
        }
        return added.firstOrNull()
    }

    /**
     * Parses ALL supported configs present in raw clipboard text (multi-line, inline space-separated,
     * or Base64 bundle), saves them deduplicated, and probes them all concurrently in a fast Xray batch.
     */
    fun addMultiplePinnedFromRawConfig(
        rawText: String,
        onBatchProbed: ((okCount: Int, totalCount: Int) -> Unit)? = null,
    ): List<app.subscanner.android.core.PinnedNode> {
        val candidates = SubParser.extractConfigLines(rawText)
        if (candidates.isEmpty()) return emptyList()
        val nowTime = nowTimeString()
        val uniqueNew = LinkedHashMap<String, app.subscanner.android.core.PinnedNode>()
        for (raw in candidates) {
            val details = SubParser.parseConfig(raw) ?: continue
            val key = details.dedupKey()
            if (uniqueNew.containsKey(key)) continue
            val remark = SubParser.extractRemark(raw).ifBlank { details.host }
            uniqueNew[key] = app.subscanner.android.core.PinnedNode(
                id = key,
                rawConfig = raw,
                remark = remark,
                protocol = details.protocol,
                net = details.net,
                country = "Saved",
                countryCode = "GL",
                exitIp = details.host,
                lastPingMs = 0,
                pinnedAt = nowTime,
            )
        }
        if (uniqueNew.isEmpty()) return emptyList()
        val addedList = uniqueNew.values.toList()
        val addedIds = uniqueNew.keys
        val next = (addedList + _state.value.pinnedNodes.filterNot { it.id in addedIds }).take(200)
        savePinnedNodes(next)
        _state.update { it.copy(pinnedNodes = next) }
        if (addedList.size == 1) {
            val only = addedList.first()
            appendLog("Pinned custom ${only.protocol.uppercase()} node: ${only.remark} · testing ping…", LogLevel.OK)
            probePinnedNode(only.id) { probed ->
                onBatchProbed?.invoke(if (probed != null) 1 else 0, 1)
            }
        } else {
            appendLog("Pinned ${addedList.size} configs from clipboard · batch testing ping…", LogLevel.OK)
            probePinnedSubset(addedIds, onBatchProbed)
        }
        return addedList
    }

    fun probePinnedNode(
        id: String,
        onProbed: ((app.subscanner.android.core.PinnedNode?) -> Unit)? = null,
    ) {
        val target = _state.value.pinnedNodes.firstOrNull { it.id == id } ?: run {
            onProbed?.invoke(null)
            return
        }
        val details = SubParser.parseConfig(target.rawConfig) ?: run {
            onProbed?.invoke(null)
            return
        }
        _state.update { it.copy(probingPinnedIds = it.probingPinnedIds + id) }
        scope.launch(Dispatchers.IO) {
            var updated: app.subscanner.android.core.PinnedNode? = null
            try {
                val parsed = ParsedNode(rawConfig = target.rawConfig, details = details)
                val verified = pinProbeEngine.testBatch(
                    candidates = listOf(parsed),
                    timeoutSec = maxOf(_state.value.settings.timeoutSec, 7),
                    allowInsecure = _state.value.settings.allowInsecureTls,
                    isCancelled = { false },
                    onDiagnostic = { msg, lvl -> appendLog(msg, lvl) },
                    delayMode = _state.value.settings.delayTestMode,
                    delayType = _state.value.settings.delayTestType,
                ).firstOrNull()

                if (verified != null) {
                    var savedList: List<app.subscanner.android.core.PinnedNode>? = null
                    _state.update { st ->
                        val nextList = st.pinnedNodes.map { item ->
                            if (item.id == id) {
                                item.copy(
                                    country = verified.country,
                                    countryCode = verified.countryCode,
                                    exitIp = verified.exitIp,
                                    lastPingMs = verified.pingMs,
                                ).also { updated = it }
                            } else item
                        }
                        savedList = nextList
                        st.copy(pinnedNodes = nextList, probingPinnedIds = st.probingPinnedIds - id)
                    }
                    savedList?.let(::savePinnedNodes)
                    appendLog(
                        "Pinned ping OK: ${target.remark} → ${verified.countryCode} · ${verified.pingMs}ms (${verified.exitIp})",
                        LogLevel.OK,
                    )
                } else {
                    var savedList: List<app.subscanner.android.core.PinnedNode>? = null
                    _state.update { st ->
                        val nextList = st.pinnedNodes.map { item ->
                            if (item.id == id) item.copy(lastPingMs = -1) else item
                        }
                        savedList = nextList
                        st.copy(pinnedNodes = nextList, probingPinnedIds = st.probingPinnedIds - id)
                    }
                    savedList?.let(::savePinnedNodes)
                    appendLog("Pinned ping failed / unreachable: ${target.remark}", LogLevel.WARN)
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(probingPinnedIds = it.probingPinnedIds - id) }
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(probingPinnedIds = it.probingPinnedIds - id) }
                appendLog("Pinned ping error: ${e.message ?: e.javaClass.simpleName}", LogLevel.ERR)
            }
            withContext(Dispatchers.Main) { onProbed?.invoke(updated) }
        }
    }

    fun probeAllPinnedNodes(
        onFinished: ((okCount: Int, totalCount: Int) -> Unit)? = null,
    ) {
        val allIds = _state.value.pinnedNodes.map { it.id }.toSet()
        probePinnedSubset(allIds, onFinished)
    }

    private fun probePinnedSubset(
        targetIds: Set<String>,
        onFinished: ((okCount: Int, totalCount: Int) -> Unit)? = null,
    ) {
        val snapshot = _state.value.pinnedNodes.filter { it.id in targetIds }
        if (snapshot.isEmpty()) {
            onFinished?.invoke(0, 0)
            return
        }
        val parseable = snapshot.mapNotNull { item ->
            val d = SubParser.parseConfig(item.rawConfig) ?: return@mapNotNull null
            item.id to ParsedNode(rawConfig = item.rawConfig, details = d)
        }
        if (parseable.isEmpty()) {
            onFinished?.invoke(0, snapshot.size)
            return
        }
        val runIds = parseable.map { it.first }.toSet()
        _state.update { it.copy(probingPinnedIds = it.probingPinnedIds + runIds) }
        appendLog("Batch scanning ${parseable.size} pinned configs with Xray…", LogLevel.INFO)

        scope.launch(Dispatchers.IO) {
            val verifiedByKey = ConcurrentHashMap<String, VerifiedNode>()
            val timeoutSec = maxOf(_state.value.settings.timeoutSec, 6)
            val allowInsecure = _state.value.settings.allowInsecureTls
            try {
                val idByDedup = parseable.associate { (id, node) -> node.details.dedupKey() to id }
                val batchSize = _state.value.settings.batchTestConcurrency.coerceIn(1, 32)
                for (chunk in parseable.map { it.second }.chunked(batchSize)) {
                    pinProbeEngine.testBatch(
                        candidates = chunk,
                        timeoutSec = timeoutSec,
                        allowInsecure = allowInsecure,
                        isCancelled = { false },
                        onDiagnostic = { msg, lvl -> appendLog(msg, lvl) },
                        delayMode = _state.value.settings.delayTestMode,
                        delayType = _state.value.settings.delayTestType,
                        onNodeVerified = { v ->
                            val key = idByDedup[v.details.dedupKey()] ?: v.details.dedupKey()
                            verifiedByKey[key] = v
                            var toSave: List<app.subscanner.android.core.PinnedNode>? = null
                            _state.update { st ->
                                val nextList = st.pinnedNodes.map { item ->
                                    if (item.id == key) {
                                        item.copy(
                                            country = v.country,
                                            countryCode = v.countryCode,
                                            exitIp = v.exitIp,
                                            lastPingMs = v.pingMs,
                                        )
                                    } else item
                                }
                                toSave = nextList
                                st.copy(pinnedNodes = nextList, probingPinnedIds = st.probingPinnedIds - key)
                            }
                            toSave?.let(::savePinnedNodes)
                        },
                    )
                }
                // Mark any unverified nodes in this subset as unreachable (-1) and sort healthy fastest-first
                var finalSaved: List<app.subscanner.android.core.PinnedNode>? = null
                _state.update { st ->
                    val nextList = st.pinnedNodes.map { item ->
                        if (item.id in runIds && !verifiedByKey.containsKey(item.id)) {
                            item.copy(lastPingMs = -1)
                        } else item
                    }.sortedWith(
                        compareBy<app.subscanner.android.core.PinnedNode> {
                            when {
                                it.lastPingMs > 0 -> 0
                                it.lastPingMs == 0 -> 1
                                else -> 2
                            }
                        }.thenBy { if (it.lastPingMs > 0) it.lastPingMs else Int.MAX_VALUE },
                    )
                    finalSaved = nextList
                    st.copy(pinnedNodes = nextList, probingPinnedIds = st.probingPinnedIds - runIds)
                }
                finalSaved?.let(::savePinnedNodes)
                appendLog(
                    "Pinned batch scan complete: ${verifiedByKey.size}/${parseable.size} reachable",
                    LogLevel.OK,
                )
            } catch (e: CancellationException) {
                _state.update { it.copy(probingPinnedIds = it.probingPinnedIds - runIds) }
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(probingPinnedIds = it.probingPinnedIds - runIds) }
                appendLog("Pinned batch scan error: ${e.message ?: e.javaClass.simpleName}", LogLevel.ERR)
            }
            withContext(Dispatchers.Main) {
                onFinished?.invoke(verifiedByKey.size, parseable.size)
            }
        }
    }

    fun togglePinNode(node: VerifiedNode): Boolean {
        val key = node.details.dedupKey()
        val current = _state.value.pinnedNodes
        val exists = current.any { it.id == key }
        val next = if (exists) {
            current.filterNot { it.id == key }
        } else {
            val remark = SubParser.extractRemark(node.rawConfig).ifBlank { node.exitIp }
            val pinned = app.subscanner.android.core.PinnedNode(
                id = key,
                rawConfig = node.rawConfig,
                remark = remark,
                protocol = node.details.protocol,
                net = node.details.net,
                country = node.country,
                countryCode = node.countryCode,
                exitIp = node.exitIp,
                lastPingMs = node.pingMs,
                pinnedAt = nowTimeString(),
            )
            listOf(pinned) + current
        }
        savePinnedNodes(next)
        _state.update { it.copy(pinnedNodes = next) }
        return !exists
    }

    fun removePinnedNode(id: String) {
        val next = _state.value.pinnedNodes.filterNot { it.id == id }
        savePinnedNodes(next)
        _state.update { it.copy(pinnedNodes = next, probingPinnedIds = it.probingPinnedIds - id) }
    }

    private fun loadPinnedNodes(p: SharedPreferences): List<app.subscanner.android.core.PinnedNode> {
        val raw = app.subscanner.android.core.SecureStore.getStringAndMigrate(p, KEY_PINNED_NODES, "").ifEmpty { return emptyList() }
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<app.subscanner.android.core.PinnedNode>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rawCfg = obj.optString("rawConfig", "")
            val id = obj.optString("id", "")
            if (rawCfg.isEmpty() || id.isEmpty()) continue
            out.add(
                app.subscanner.android.core.PinnedNode(
                    id = id,
                    rawConfig = rawCfg,
                    remark = obj.optString("remark", ""),
                    protocol = obj.optString("protocol", ""),
                    net = obj.optString("net", ""),
                    country = obj.optString("country", ""),
                    countryCode = obj.optString("countryCode", ""),
                    exitIp = obj.optString("exitIp", ""),
                    lastPingMs = obj.optInt("lastPingMs", 0),
                    pinnedAt = obj.optString("pinnedAt", ""),
                ),
            )
        }
        return out
    }

    private fun savePinnedNodes(list: List<app.subscanner.android.core.PinnedNode>) {
        val arr = JSONArray()
        for (item in list.take(200)) {
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("rawConfig", item.rawConfig)
                    .put("remark", item.remark)
                    .put("protocol", item.protocol)
                    .put("net", item.net)
                    .put("country", item.country)
                    .put("countryCode", item.countryCode)
                    .put("exitIp", item.exitIp)
                    .put("lastPingMs", item.lastPingMs)
                    .put("pinnedAt", item.pinnedAt),
            )
        }
        prefs?.let { app.subscanner.android.core.SecureStore.putString(it, KEY_PINNED_NODES, arr.toString()) }
    }

    fun getExportsDir(): File? = exportsDir

    /** Rename a sub to a custom name (Armin, 2026-12-27); persists and retags its configs. */
    fun renamePrivateSub(id: String, newName: String) {
        val clean = newName.trim().take(60)
        if (clean.isEmpty()) return
        val next = _state.value.privateSubs.map {
            if (it.id == id) it.copy(name = clean, nameCustomized = true) else it
        }
        savePrivateSubs(next)
        _state.update { it.copy(privateSubs = next) }
    }

    /** Rename a local sub (txt import / pasted configs); blank resets to the file name. */
    fun renameImportedFile(id: String, newName: String) {
        val clean = newName.trim().take(60)
        val next = _state.value.importedFiles.map {
            if (it.id == id) it.copy(customName = clean) else it
        }
        saveImportedFiles(next)
        _state.update { it.copy(importedFiles = next) }
    }

    /**
     * Pasted configs become a local sub (Armin, 2026-12-27: everything is
     * added sub-style) — same storage/probe path as a .txt import.
     */
    fun addPastedConfigsAsSub(
        name: String,
        rawText: String,
        onDone: ((ImportedTextSource?) -> Unit)? = null,
    ) {
        val extracted = ImportDetector.detect(rawText).configLines
        val dir = importedDir
        if (extracted.isEmpty() || dir == null) {
            onDone?.invoke(null)
            return
        }
        scope.launch(Dispatchers.IO) {
            val created = runCatching {
                val id = UUID.randomUUID().toString()
                val target = File(dir, "$id.txt")
                target.writeText(extracted.joinToString("\n"), Charsets.UTF_8)
                ImportedTextSource(
                    id = id,
                    fileName = name.trim().ifBlank { "Pasted configs" },
                    filePath = target.absolutePath,
                    configCount = extracted.size,
                    addedAt = nowTimeString(),
                    cachedConfigs = extracted.take(500),
                    origin = "paste",
                )
            }.getOrNull()
            if (created != null) {
                val next = _state.value.importedFiles + created
                saveImportedFiles(next)
                _state.update { it.copy(importedFiles = next) }
                appendLog("Pasted ${created.configCount} configs as sub ${created.displayName}", LogLevel.OK)
                probeImportedFileConfigs(created.id)
            }
            withContext(Dispatchers.Main) { onDone?.invoke(created) }
        }
    }

    /**
     * Unified raw-text import (QR payloads; also usable for paste): the
     * content is auto-detected — configs become a local sub, subscription
     * URL(s) become subscriptions, recognized-but-unsupported profiles
     * (WireGuard/OpenVPN) fail with a clear reason. Works while the VPN is
     * connected; importing never touches the tunnel.
     */
    fun importRawText(
        name: String,
        rawText: String,
        onDone: ((RawImportOutcome) -> Unit)? = null,
    ) {
        val detection = ImportDetector.detect(rawText)
        if (detection.unsupportedReason != null) {
            appendLog("Import skipped: ${detection.unsupportedReason}", LogLevel.WARN)
            onDone?.invoke(
                RawImportOutcome(detection.kind, 0, 0, detection.unsupportedReason),
            )
            return
        }
        if (detection.configLines.isNotEmpty()) {
            addPastedConfigsAsSub(name, detection.configLines.joinToString("\n"))
            appendLog(
                "Imported ${detection.configLines.size} configs (${detection.kind.name.lowercase()})",
                LogLevel.OK,
            )
        }
        detection.subscriptionUrls.forEach { subUrl ->
            addPrivateSub("", subUrl)
        }
        if (detection.subscriptionUrls.isNotEmpty()) {
            appendLog(
                "Imported ${detection.subscriptionUrls.size} subscription link(s) (${detection.kind.name.lowercase()})",
                LogLevel.OK,
            )
        }
        onDone?.invoke(
            RawImportOutcome(
                kind = detection.kind,
                configCount = detection.configLines.size,
                subscriptionCount = detection.subscriptionUrls.size,
            ),
        )
    }

    fun addPrivateSub(
        name: String,
        url: String,
        onDone: ((app.subscanner.android.core.PrivateSub?) -> Unit)? = null,
    ) {
        val rawInput = url.trim()
        val cleanedUrl = rawInput.substringBefore("#").trim()
        val fragName = rawInput.substringAfter("#", "").takeIf { rawInput.contains("#") && it.isNotBlank() }
            ?.let { runCatching { java.net.URLDecoder.decode(it, Charsets.UTF_8.name()) }.getOrDefault(it).trim() }
            .orEmpty()
        if (!cleanedUrl.startsWith("http://", ignoreCase = true) &&
            !cleanedUrl.startsWith("https://", ignoreCase = true)
        ) {
            onDone?.invoke(null)
            return
        }
        if (SubFetcher.isBlockedSubscriptionUrl(cleanedUrl)) {
            appendLog(
                "Blocked private/local subscription URL: ${SubFetcher.redactUrlForLog(cleanedUrl)}",
                LogLevel.WARN,
            )
            onDone?.invoke(null)
            return
        }
        val cleanName = name.trim().ifBlank { fragName }.ifBlank { shortUrl(cleanedUrl).take(28) }
        val existing = _state.value.privateSubs.firstOrNull { it.url.equals(cleanedUrl, ignoreCase = true) }
        val sub = existing?.copy(
            name = if (name.isNotBlank() || fragName.isNotBlank()) cleanName else existing.name,
        ) ?: app.subscanner.android.core.PrivateSub(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            url = cleanedUrl,
        )
        val next = listOf(sub) + _state.value.privateSubs.filterNot { it.id == sub.id }
        savePrivateSubs(next)
        _state.update { it.copy(privateSubs = next) }
        refreshPrivateSub(sub.id) { refreshed ->
            // Ping the freshly added personal sub's configs right away,
            // like other configs are pinged on app entry.
            if (refreshed != null && refreshed.cachedConfigs.isNotEmpty()) {
                probePrivateSubConfigs(sub.id)
            }
            onDone?.invoke(refreshed)
        }
    }

    fun refreshPrivateSub(
        id: String,
        onDone: ((app.subscanner.android.core.PrivateSub?) -> Unit)? = null,
    ) {
        val target = _state.value.privateSubs.firstOrNull { it.id == id } ?: run {
            onDone?.invoke(null)
            return
        }
        val refreshGen = refreshGenerations
            .computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
        _state.update { it.copy(refreshingSubIds = it.refreshingSubIds + id) }
        scope.launch(Dispatchers.IO) {
            val res = fetcher.fetchPrivateSubscription(target.url)
            if (refreshGen != refreshGenerations[id]?.get()) {
                // A newer refresh superseded this one; do not overwrite it
                // or clear its refreshing flag.
                withContext(Dispatchers.Main) { onDone?.invoke(null) }
                return@launch
            }
            var updatedItem: app.subscanner.android.core.PrivateSub? = null
            var toSave: List<app.subscanner.android.core.PrivateSub>? = null
            _state.update { st ->
                val nextList = st.privateSubs.map { item ->
                    if (item.id == id) {
                        val ui = res.userInfo
                        val nextItem = if (res.error.isEmpty()) {
                            item.copy(
                                name = if (!item.nameCustomized && (item.name.isBlank() || item.name == shortUrl(item.url).take(28))) {
                                    res.profileTitle?.takeIf { it.isNotBlank() } ?: item.name
                                } else item.name,
                                uploadBytes = ui?.uploadBytes ?: item.uploadBytes,
                                downloadBytes = ui?.downloadBytes ?: item.downloadBytes,
                                totalBytes = ui?.totalBytes ?: item.totalBytes,
                                expireEpochSec = ui?.expireEpochSec ?: item.expireEpochSec,
                                configCount = res.configs.size,
                                cachedConfigs = res.configs.take(500),
                                lastRefreshedAt = nowTimeString(),
                                lastError = "",
                            )
                        } else {
                            item.copy(
                                name = if (!item.nameCustomized && (item.name.isBlank() || item.name == shortUrl(item.url).take(28))) {
                                    res.profileTitle?.takeIf { it.isNotBlank() } ?: item.name
                                } else item.name,
                                uploadBytes = ui?.uploadBytes ?: item.uploadBytes,
                                downloadBytes = ui?.downloadBytes ?: item.downloadBytes,
                                totalBytes = ui?.totalBytes ?: item.totalBytes,
                                expireEpochSec = ui?.expireEpochSec ?: item.expireEpochSec,
                                lastError = res.error,
                                lastRefreshedAt = nowTimeString(),
                            )
                        }
                        updatedItem = nextItem
                        nextItem
                    } else item
                }
                toSave = nextList
                st.copy(privateSubs = nextList, refreshingSubIds = st.refreshingSubIds - id)
            }
            toSave?.let(::savePrivateSubs)
            if (res.error.isEmpty()) {
                appendLog("Private sub refreshed: ${updatedItem?.name ?: target.name} (${res.configs.size} configs)", LogLevel.OK)
            } else {
                appendLog("Private sub issue (${target.name}): ${res.error}", LogLevel.WARN)
            }
            withContext(Dispatchers.Main) { onDone?.invoke(updatedItem) }
        }
    }

    fun probePrivateSubConfigs(
        id: String,
        onFinished: ((okCount: Int, totalCount: Int) -> Unit)? = null,
    ) {
        val target = _state.value.privateSubs.firstOrNull { it.id == id } ?: run {
            onFinished?.invoke(0, 0)
            return
        }
        probeSourceConfigs(id, target.cachedConfigs, target.name, onFinished)
    }

    /** Ping an imported .txt source's configs, same as a private sub. */
    fun probeImportedFileConfigs(
        id: String,
        onFinished: ((okCount: Int, totalCount: Int) -> Unit)? = null,
    ) {
        val target = _state.value.importedFiles.firstOrNull { it.id == id } ?: run {
            onFinished?.invoke(0, 0)
            return
        }
        probeSourceConfigs(id, target.cachedConfigs, target.displayName, onFinished)
    }

    private fun probeSourceConfigs(
        id: String,
        configs: List<String>,
        displayName: String,
        onFinished: ((okCount: Int, totalCount: Int) -> Unit)? = null,
    ) {
        val parseable = configs.mapNotNull { raw ->
            val d = SubParser.parseConfig(raw) ?: return@mapNotNull null
            ParsedNode(rawConfig = raw, details = d)
        }
        val probeGen = probeGenerations
            .computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
        if (parseable.isEmpty()) {
            // Clear stale results even when nothing is left to probe.
            _state.update {
                it.copy(privateSubNodeResults = it.privateSubNodeResults + (id to emptyMap()))
            }
            onFinished?.invoke(0, 0)
            return
        }
        // Replace previous results up front: nodes that died since the last
        // probe must not linger in the country lists during/after this one.
        _state.update {
            it.copy(
                probingSubIds = it.probingSubIds + id,
                privateSubNodeResults = it.privateSubNodeResults + (id to emptyMap()),
            )
        }
        appendLog("Testing ${parseable.size} configs in source $displayName…", LogLevel.INFO)
        scope.launch(Dispatchers.IO) {
            val found = ConcurrentHashMap<String, VerifiedNode>()
            val timeoutSec = maxOf(_state.value.settings.timeoutSec, 6)
            val allowInsecure = _state.value.settings.allowInsecureTls
            try {
                val batchSize = _state.value.settings.batchTestConcurrency.coerceIn(1, 32)
                for (chunk in parseable.chunked(batchSize)) {
                    pinProbeEngine.testBatch(
                        candidates = chunk,
                        timeoutSec = timeoutSec,
                        allowInsecure = allowInsecure,
                        isCancelled = { false },
                        onDiagnostic = { msg, lvl -> appendLog(msg, lvl) },
                        delayMode = _state.value.settings.delayTestMode,
                        delayType = _state.value.settings.delayTestType,
                        onNodeVerified = { v ->
                            if (probeGen == probeGenerations[id]?.get()) {
                                val key = v.details.dedupKey()
                                found[key] = v
                                _state.update { st ->
                                    val prevMap = st.privateSubNodeResults[id].orEmpty()
                                    st.copy(
                                        privateSubNodeResults = st.privateSubNodeResults + (id to (prevMap + (key to v))),
                                    )
                                }
                            }
                        },
                    )
                }
                appendLog("Source scan complete: ${found.size}/${parseable.size} reachable ($displayName)", LogLevel.OK)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                appendLog("Source scan error: ${e.message ?: e.javaClass.simpleName}", LogLevel.ERR)
            } finally {
                if (probeGen == probeGenerations[id]?.get()) {
                    _state.update { it.copy(probingSubIds = it.probingSubIds - id) }
                }
            }
            withContext(Dispatchers.Main) { onFinished?.invoke(found.size, parseable.size) }
        }
    }

    fun refreshAllPrivateSubs() {
        _state.value.privateSubs.forEach { refreshPrivateSub(it.id) }
    }

    fun removePrivateSub(id: String) {
        val next = _state.value.privateSubs.filterNot { it.id == id }
        savePrivateSubs(next)
        _state.update {
            it.copy(
                privateSubs = next,
                refreshingSubIds = it.refreshingSubIds - id,
                probingSubIds = it.probingSubIds - id,
                privateSubNodeResults = it.privateSubNodeResults - id,
            )
        }
    }

    private fun loadPrivateSubs(p: SharedPreferences): List<app.subscanner.android.core.PrivateSub> {
        val raw = app.subscanner.android.core.SecureStore.getStringAndMigrate(p, KEY_PRIVATE_SUBS, "").ifEmpty { return emptyList() }
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<app.subscanner.android.core.PrivateSub>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url", "").trim()
            if (url.isEmpty()) continue
            val cfgsArr = o.optJSONArray("cachedConfigs")
            val cfgs = if (cfgsArr != null) {
                List(cfgsArr.length()) { idx -> cfgsArr.optString(idx, "") }.filter { it.isNotBlank() }
            } else emptyList()
            out.add(
                app.subscanner.android.core.PrivateSub(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    name = o.optString("name", ""),
                    url = url,
                    uploadBytes = o.optLong("uploadBytes", 0L).coerceAtLeast(0L),
                    downloadBytes = o.optLong("downloadBytes", 0L).coerceAtLeast(0L),
                    totalBytes = o.optLong("totalBytes", 0L).coerceAtLeast(0L),
                    expireEpochSec = o.optLong("expireEpochSec", 0L).coerceAtLeast(0L),
                    lastRefreshedAt = o.optString("lastRefreshedAt", ""),
                    configCount = o.optInt("configCount", cfgs.size).coerceAtLeast(0),
                    cachedConfigs = cfgs,
                    nameCustomized = o.optBoolean("nameCustomized", false),
                ),
            )
        }
        return out
    }

    private fun savePrivateSubs(list: List<app.subscanner.android.core.PrivateSub>) {
        val arr = JSONArray()
        for (item in list.take(50)) {
            val cfgsArr = JSONArray()
            item.cachedConfigs.take(500).forEach { cfgsArr.put(it) }
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("url", item.url)
                    .put("uploadBytes", item.uploadBytes)
                    .put("downloadBytes", item.downloadBytes)
                    .put("totalBytes", item.totalBytes)
                    .put("expireEpochSec", item.expireEpochSec)
                    .put("lastRefreshedAt", item.lastRefreshedAt)
                    .put("configCount", item.configCount)
                    .put("cachedConfigs", cfgsArr)
                    .put("nameCustomized", item.nameCustomized),
            )
        }
        prefs?.let { app.subscanner.android.core.SecureStore.putString(it, KEY_PRIVATE_SUBS, arr.toString()) }
    }

    fun buildBackupPayload(): app.subscanner.android.core.BackupManager.BackupPayload {
        val st = _state.value
        // Imported/pasted local subs exist only as files on this device;
        // carry their full config text so a restore does not lose them.
        val imported = st.importedFiles.mapNotNull { src ->
            val text = readImportedSourceText(src)
                ?: src.cachedConfigs.joinToString("\n")
            if (text.isBlank()) {
                null
            } else {
                app.subscanner.android.core.BackupManager.ImportedSourceBackup(
                    name = src.displayName,
                    // Matches BackupManager's per-file restore cap.
                    configsText = text.take(MAX_BACKUP_IMPORTED_CHARS),
                )
            }
        }
        return app.subscanner.android.core.BackupManager.BackupPayload(
            linksText = "",
            privateSubs = st.privateSubs,
            pinnedNodes = st.pinnedNodes,
            settings = st.settings,
            importedFiles = imported,
        )
    }

    private const val MAX_BACKUP_IMPORTED_CHARS = 2 * 1024 * 1024

    /** Full text of an imported source file, only from the app-owned dir. */
    private fun readImportedSourceText(src: ImportedTextSource): String? {
        val dir = importedDir ?: return null
        return try {
            val base = dir.canonicalFile
            val f = File(src.filePath).canonicalFile
            if (f.parentFile == base && f.exists() && f.isFile) {
                f.readText(Charsets.UTF_8)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun applyBackupPayload(payload: app.subscanner.android.core.BackupManager.BackupPayload) {
        // Old backups carry scan links; they become subs like at init.
        val restoredSubs = payload.privateSubs +
            app.subscanner.android.core.migrateScanLinksToSubs(payload.linksText, payload.privateSubs)
        savePrivateSubs(restoredSubs)
        savePinnedNodes(payload.pinnedNodes)
        updateSettings { payload.settings }

        // Imported/pasted local subs: replace the current set with the
        // backup's. An empty list means a pre-v2 backup (or genuinely
        // none); keep current local subs then instead of wiping them.
        val oldImported = _state.value.importedFiles
        val restoredImported = if (payload.importedFiles.isEmpty()) {
            null
        } else {
            restoreImportedFiles(payload.importedFiles)
        }
        if (restoredImported != null) {
            saveImportedFiles(restoredImported)
            deleteImportedSourceFiles(oldImported)
        }
        _state.update {
            it.copy(
                linksText = "",
                privateSubs = restoredSubs,
                pinnedNodes = payload.pinnedNodes,
                settings = payload.settings,
                importedFiles = restoredImported ?: it.importedFiles,
                privateSubNodeResults = if (restoredImported != null) {
                    it.privateSubNodeResults - oldImported.map { f -> f.id }.toSet()
                } else {
                    it.privateSubNodeResults
                },
            )
        }
        appendLog(
            "Backup restored: ${payload.pinnedNodes.size} pinned, ${restoredSubs.size} subs" +
                (restoredImported?.let { ", ${it.size} local subs" } ?: ""),
            LogLevel.OK,
        )
    }

    /** Writes restored local subs back into the app-owned imported dir. */
    private fun restoreImportedFiles(
        backups: List<app.subscanner.android.core.BackupManager.ImportedSourceBackup>,
    ): List<ImportedTextSource>? {
        val dir = importedDir ?: run {
            appendLog("Backup local subs skipped: storage not initialized", LogLevel.WARN)
            return null
        }
        val out = ArrayList<ImportedTextSource>()
        for (backup in backups) {
            val extracted = SubParser.extractConfigLines(backup.configsText)
            if (extracted.isEmpty()) continue
            val id = UUID.randomUUID().toString()
            val target = File(dir, "$id.txt")
            val written = try {
                target.writeText(extracted.joinToString("\n"), Charsets.UTF_8)
                true
            } catch (_: Throwable) {
                false
            }
            if (!written) continue
            val safeName = backup.name.replace(Regex("[^A-Za-z0-9._\\-\\u0600-\\u06FF ]"), "_")
                .trim().ifEmpty { "imported.txt" }
            out.add(
                ImportedTextSource(
                    id = id,
                    fileName = safeName,
                    filePath = target.absolutePath,
                    configCount = extracted.size,
                    addedAt = nowTimeString(),
                    cachedConfigs = extracted.take(500),
                    origin = "txt",
                ),
            )
        }
        return out
    }

    private fun deleteImportedSourceFiles(files: List<ImportedTextSource>) {
        val dir = importedDir ?: return
        scope.launch(Dispatchers.IO) {
            val base = runCatching { dir.canonicalFile }.getOrNull() ?: return@launch
            for (src in files) {
                runCatching {
                    val f = File(src.filePath).canonicalFile
                    if (f.parentFile == base && f.exists()) f.delete()
                }
            }
        }
    }

    /**
     * Unified file import with auto-detection: share-link lists, Base64
     * bundles, Xray/sing-box JSON, Clash YAML and SIP008 become a local
     * sub; a file holding only subscription URL(s) adds subscriptions;
     * WireGuard/OpenVPN profiles fail with a clear reason. Works while
     * the VPN is connected; importing never touches the tunnel.
     */
    fun importTextFile(
        context: Context,
        uri: Uri,
        onResult: (FileImportOutcome) -> Unit,
    ) {
        init(context)
        val appCtx = context.applicationContext
        val dir = importedDir ?: run {
            onResult(FileImportOutcome())
            return
        }
        scope.launch(Dispatchers.IO) {
            var outcome = FileImportOutcome()
            runCatching {
                val rawName = resolveDisplayName(appCtx, uri) ?: "configs.txt"
                val safeName = rawName.replace(Regex("[^A-Za-z0-9._\\-\\u0600-\\u06FF ]"), "_").trim().ifEmpty { "configs.txt" }
                val bytes = appCtx.contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (total < MAX_IMPORT_BYTES) {
                        val read = input.read(buf, 0, minOf(buf.size, MAX_IMPORT_BYTES - total))
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        total += read
                    }
                    out.toByteArray()
                } ?: return@runCatching

                val content = bytes.toString(Charsets.UTF_8)
                val detection = ImportDetector.detect(content, fileNameHint = rawName)
                outcome = FileImportOutcome(
                    kind = detection.kind,
                    unsupportedReason = detection.unsupportedReason,
                )
                if (detection.unsupportedReason != null) {
                    appendLog("Skipped file $safeName: ${detection.unsupportedReason}", LogLevel.WARN)
                    return@runCatching
                }

                if (detection.configLines.isNotEmpty()) {
                    val extracted = detection.configLines
                    val id = UUID.randomUUID().toString()
                    val target = File(dir, "$id.txt")
                    val tmp = File(dir, "$id.txt.tmp")
                    tmp.writeText(extracted.joinToString("\n"), Charsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(extracted.joinToString("\n"), Charsets.UTF_8)
                        tmp.delete()
                    }
                    val imported = ImportedTextSource(
                        id = id,
                        fileName = safeName,
                        filePath = target.absolutePath,
                        configCount = extracted.size,
                        addedAt = nowTimeString(),
                        cachedConfigs = extracted.take(500),
                    )
                    val next = _state.value.importedFiles + imported
                    saveImportedFiles(next)
                    _state.update { it.copy(importedFiles = next) }
                    appendLog(
                        "Imported ${imported.configCount} configs from ${imported.fileName} (${detection.kind.name.lowercase()})",
                        LogLevel.OK,
                    )
                    outcome = outcome.copy(source = imported)
                    // A file import is a local sub: ping its configs right
                    // away, exactly like a freshly pasted personal sub.
                    probeImportedFileConfigs(imported.id)
                }

                if (detection.subscriptionUrls.isNotEmpty()) {
                    detection.subscriptionUrls.forEach { subUrl ->
                        addPrivateSub("", subUrl)
                    }
                    appendLog(
                        "Imported ${detection.subscriptionUrls.size} subscription link(s) from $safeName",
                        LogLevel.OK,
                    )
                    outcome = outcome.copy(subscriptionCount = detection.subscriptionUrls.size)
                }

                if (detection.configLines.isEmpty() && detection.subscriptionUrls.isEmpty()) {
                    appendLog("Skipped file $safeName: no supported configs found", LogLevel.WARN)
                }
            }
            withContext(Dispatchers.Main) { onResult(outcome) }
        }
    }

    fun removeImportedFile(id: String) {
        val current = _state.value.importedFiles
        val target = current.firstOrNull { it.id == id } ?: return
        val next = current.filterNot { it.id == id }
        saveImportedFiles(next)
        _state.update {
            it.copy(
                importedFiles = next,
                probingSubIds = it.probingSubIds - id,
                privateSubNodeResults = it.privateSubNodeResults - id,
            )
        }
        importedDir?.let { dir ->
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val base = dir.canonicalFile
                    val f = File(target.filePath).canonicalFile
                    if (f.parentFile == base && f.exists()) {
                        f.delete()
                    }
                }
            }
        }
        appendLog("Removed imported file ${target.fileName}", LogLevel.INFO)
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun loadImportedFiles(p: SharedPreferences, dir: File): List<ImportedTextSource> {
        val raw = p.getString(KEY_IMPORTED_FILES, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val base = runCatching { dir.canonicalFile }.getOrNull() ?: return emptyList()
        val out = ArrayList<ImportedTextSource>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val path = obj.optString("filePath", "")
            val f = runCatching { File(path).canonicalFile }.getOrNull() ?: continue
            if (f.parentFile == base && f.exists() && f.isFile) {
                out.add(
                    ImportedTextSource(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        fileName = obj.optString("fileName", f.name),
                        filePath = f.absolutePath,
                        configCount = obj.optInt("configCount", 0),
                        addedAt = obj.optString("addedAt", ""),
                        cachedConfigs = runCatching {
                            SubParser.extractConfigLines(f.readText(Charsets.UTF_8)).take(500)
                        }.getOrDefault(emptyList()),
                        customName = obj.optString("customName", ""),
                        origin = obj.optString("origin", "txt"),
                    ),
                )
            }
        }
        return out
    }

    private fun saveImportedFiles(list: List<ImportedTextSource>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("fileName", item.fileName)
                    .put("filePath", item.filePath)
                    .put("configCount", item.configCount)
                    .put("addedAt", item.addedAt)
                    .put("customName", item.customName)
                    .put("origin", item.origin),
            )
        }
        prefs?.edit()?.putString(KEY_IMPORTED_FILES, arr.toString())?.apply()
    }

    fun updateSettings(transform: (ScanSettings) -> ScanSettings) {
        val next = transform(_state.value.settings).normalized()
        prefs?.edit()
            ?.putInt(KEY_CONCURRENCY, next.concurrency)
            ?.putInt(KEY_TIMEOUT, next.timeoutSec)
            ?.putInt(KEY_INTERVAL, next.autoIntervalMin)
            ?.putBoolean(KEY_ALLOW_INSECURE, next.allowInsecureTls)
            ?.putBoolean(KEY_SKIP_PRIVATE, next.skipPrivateHosts)
            ?.putBoolean(KEY_AUTO_FAILOVER, next.autoFailover)
            ?.putString(KEY_VPN_ENGINE, next.vpnEngine.name)
            ?.putString(KEY_ROUTING_MODE, next.routingMode.name)
            ?.putString(KEY_DNS_PRESET, next.dnsPreset.name)
            ?.putString(KEY_CUSTOM_DOH, next.customDohUrl)
            ?.putString(KEY_BYPASS_DOMAINS, next.bypassDomains)
            ?.putInt(KEY_VPN_MTU, next.vpnMtu)
            ?.putBoolean(KEY_BLOCK_QUIC, next.blockQuic)
            ?.putBoolean(KEY_TLS_FRAGMENT, next.tlsFragment)
            ?.putBoolean(KEY_LOCAL_PROXY, next.enableLocalProxy)
            ?.putInt(KEY_IDLE_DISCONNECT, next.idleDisconnectMin)
            ?.putString(KEY_SPLIT_MODE, next.splitTunnelMode.name)
            ?.putStringSet(KEY_SPLIT_PACKAGES, next.splitTunnelPackages)
            ?.putString(KEY_THEME, next.themeMode.name)
            ?.putString(KEY_ACCENT_PRESET, next.accentPreset.name)
            ?.putString(KEY_LANG, next.language.name)
            ?.putString(KEY_DELAY_TEST_MODE, next.delayTestMode.name)
            ?.putString(KEY_DELAY_TEST_TYPE, next.delayTestType.name)
            ?.putInt(KEY_BATCH_TEST_CONCURRENCY, next.batchTestConcurrency)
            ?.apply()
        _state.update { it.copy(settings = next) }
    }

    private fun persistLastScanAsync(
        snapshot: List<CountryGroup> = _state.value.countries,
        lastUpdatedAt: String = _state.value.lastUpdatedAt,
        totalParsed: Int = _state.value.totalParsed,
        tcpReachable: Int = _state.value.tcpReachable,
    ) {
        val file = lastScanFile ?: return
        val data = ResultsExporter.LastScanSnapshot(
            countries = snapshot,
            lastUpdatedAt = lastUpdatedAt,
            totalParsed = totalParsed,
            tcpReachable = tcpReachable,
        )
        scope.launch(Dispatchers.IO) {
            runCatching { ResultsExporter.saveLastScan(file, data) }
        }
    }

    fun deleteCountry(code: String) {
        val normalized = ResultsExporter.safeCountryCode(code)
        val st = _state.value
        val updated = st.countries.filterNot { it.code == normalized }
        _state.update { it.copy(countries = updated) }
        exportsDir?.let { dir ->
            scope.launch(Dispatchers.IO) { ResultsExporter.writeToAppExports(dir, updated) }
        }
        persistLastScanAsync(updated, st.lastUpdatedAt, st.totalParsed, st.tcpReachable)
        appendLog("Removed $normalized from verified list", LogLevel.INFO)
    }

    fun clearAll() {
        stopScan()
        _state.update {
            it.copy(
                stage = ScanStage.IDLE,
                progress = 0f,
                totalParsed = 0,
                checkedPrecheck = 0,
                tcpReachable = 0,
                xrayChecked = 0,
                countries = emptyList(),
                logs = emptyList(),
                lastUpdatedAt = "",
            )
        }
        exportsDir?.let { dir ->
            scope.launch(Dispatchers.IO) { ResultsExporter.writeToAppExports(dir, emptyList()) }
        }
        persistLastScanAsync(emptyList(), "", 0, 0)
    }

    fun clearLogsOnly() {
        _state.update { it.copy(logs = emptyList()) }
    }

    fun autoStartOnLaunch(context: Context) {
        init(context)
        if (autoStartedOnLaunch.get() || _state.value.isRunning) return
        val links = _state.value.privateSubs.map { it.url }.distinct()
        val localFiles = _state.value.importedFiles
        if (links.isEmpty() && localFiles.isEmpty()) return
        if (!autoStartedOnLaunch.compareAndSet(false, true)) return
        appendLog("Auto-starting Xray scan on launch (keeping previous results visible)…", LogLevel.INFO)
        startScan(context, preserveExistingResults = true)
        // Personal-sub configs get their ping measured on app entry too,
        // not only via the manual "ping all" button.
        _state.value.privateSubs.forEach { sub ->
            if (sub.cachedConfigs.isNotEmpty()) {
                probePrivateSubConfigs(sub.id)
            } else {
                // Migrated/default sub never fetched yet: fetch, then ping.
                refreshPrivateSub(sub.id) { refreshed ->
                    if (refreshed != null && refreshed.cachedConfigs.isNotEmpty()) {
                        probePrivateSubConfigs(sub.id)
                    }
                }
            }
        }
        _state.value.importedFiles
            .filter { it.cachedConfigs.isNotEmpty() }
            .forEach { probeImportedFileConfigs(it.id) }
    }

    /**
     * Starts a scan, or attaches [onFinished] to the scan already running.
     * Returns false only when there is nothing to scan. With [singleCycle]
     * the loop stops after one cycle even if an auto-rescan interval is set
     * (the auto-best flow must connect as soon as its scan is done).
     */
    fun startScan(
        context: Context,
        preserveExistingResults: Boolean = false,
        singleCycle: Boolean = false,
        onFinished: ((Boolean) -> Unit)? = null,
    ): Boolean {
        init(context)
        val links = _state.value.privateSubs.map { it.url }.distinct()
        val localFiles = _state.value.importedFiles
        var gen = -1
        var job: Job? = null
        synchronized(scanLock) {
            val active = scanJob?.let { !it.isCompleted } == true
            if (active) {
                // Attach to the running scan's generation.
                if (onFinished != null) {
                    scanFinishedListeners.add(scanGeneration.get() to onFinished)
                }
                return true
            }
            if (links.isNotEmpty() || localFiles.isNotEmpty()) {
                gen = scanGeneration.incrementAndGet()
                cancelRequested = false
                if (onFinished != null) {
                    scanFinishedListeners.add(gen to onFinished)
                }
                _state.update { it.copy(isRunning = true) }
                job = scope.launch(start = CoroutineStart.LAZY) {
                    runScanLoop(
                        gen, context.applicationContext, links, localFiles,
                        preserveExistingResults, singleCycle,
                    )
                }
                scanJob = job
            }
        }
        val claimedJob = job
        if (gen == -1 || claimedJob == null) {
            appendLog("Add at least one subscription or .txt file.", LogLevel.WARN)
            onFinished?.invoke(false)
            return false
        }
        ScanForegroundService.start(context, gen)
        claimedJob.start()
        // Global scan (Armin, 2026-12-27): ONE scan covers everything —
        // every sub incl. the default (in the loop above)
        // and each sub/txt config's own ping (here), so tagged configs
        // in the country lists refresh together with the scan results.
        _state.value.privateSubs
            .filter { it.cachedConfigs.isNotEmpty() }
            .forEach { probePrivateSubConfigs(it.id) }
        _state.value.importedFiles
            .filter { it.cachedConfigs.isNotEmpty() }
            .forEach { probeImportedFileConfigs(it.id) }
        return true
    }

    fun stopScan() {
        val stoppedGen: Int
        val job: Job?
        synchronized(scanLock) {
            stoppedGen = scanGeneration.get()
            // Invalidate the running generation first: its finally will
            // see a stale generation and skip all shared cleanup.
            scanGeneration.incrementAndGet()
            cancelRequested = true
            job = scanJob
            scanJob = null
            // Inside the lock so a scan claimed right after cannot have
            // its xray batch stopped by this call.
            xrayEngine.stopActive()
            val hadResults = _state.value.countries.isNotEmpty()
            _state.update {
                it.copy(
                    isRunning = false,
                    stage = if (it.stage == ScanStage.DONE) ScanStage.DONE else ScanStage.STOPPED,
                )
            }
            if (hadResults) {
                appendLog("Scan stopped. Verified results preserved.", LogLevel.OK)
            } else {
                appendLog("Scan stopped.", LogLevel.INFO)
            }
        }
        job?.cancel()
        appContext?.let { ScanForegroundService.stop(it, stoppedGen) }
        val st = _state.value
        val snapshot = st.countries
        if (snapshot.isNotEmpty()) {
            exportsDir?.let { dir ->
                scope.launch(Dispatchers.IO) { ResultsExporter.writeToAppExports(dir, snapshot) }
            }
            persistLastScanAsync(snapshot, st.lastUpdatedAt, st.totalParsed, st.tcpReachable)
        }
        notifyScanFinished(false, stoppedGen)
    }

    private suspend fun runScanLoop(
        gen: Int,
        appCtx: Context,
        rawLinks: List<String>,
        localFiles: List<ImportedTextSource>,
        preserveExistingResults: Boolean = false,
        singleCycle: Boolean = false,
    ) {
        var cycle = 1
        try {
            while (isScanActive(gen)) {
                val keepOld = preserveExistingResults && _state.value.countries.isNotEmpty()
                _state.update {
                    it.copy(
                        isRunning = true,
                        stage = ScanStage.FETCH,
                        progress = 0.02f,
                        totalParsed = if (keepOld) it.totalParsed else 0,
                        checkedPrecheck = 0,
                        tcpReachable = if (keepOld) it.tcpReachable else 0,
                        xrayChecked = 0,
                        countries = if (keepOld) it.countries else emptyList(),
                        logs = if (cycle == 1 && !preserveExistingResults) emptyList() else it.logs,
                    )
                }
                appendLog("Cycle #$cycle · Resolving sources", LogLevel.INFO)
                ScanForegroundService.updateNotification(appCtx, "Fetching sources…", 5, gen)

                runSingleCycle(gen, appCtx, rawLinks, localFiles, preserveExistingResults = keepOld)

                val intervalMin = _state.value.settings.autoIntervalMin
                if (!isScanActive(gen) || singleCycle || intervalMin <= 0) break

                appendLog("Next auto-scan in ${intervalMin}m", LogLevel.INFO)
                ScanForegroundService.updateNotification(appCtx, "Waiting ${intervalMin}m for next cycle", 100, gen)
                val endAt = System.currentTimeMillis() + intervalMin * 60_000L
                while (isScanActive(gen) && System.currentTimeMillis() < endAt) {
                    delay(500)
                }
                cycle++
            }
        } catch (_: CancellationException) {
            // Handled cleanly in stopScan
        } catch (e: Throwable) {
            if (gen == scanGeneration.get()) {
                appendLog("Scanner error: ${e.message ?: e.javaClass.simpleName}", LogLevel.ERR)
                _state.update { it.copy(stage = ScanStage.ERROR) }
            }
        } finally {
            // Only the current generation cleans up shared state; a scan
            // replaced via stop+start must not stop the new scan's xray,
            // foreground service, isRunning flag, or listeners.
            var notifySuccess: Boolean? = null
            synchronized(scanLock) {
                if (gen == scanGeneration.get()) {
                    xrayEngine.stopActive()
                    _state.update { it.copy(isRunning = false) }
                    scanJob = null
                    notifySuccess = !cancelRequested && _state.value.stage == ScanStage.DONE
                }
            }
            notifySuccess?.let { success ->
                ScanForegroundService.stop(appCtx, gen)
                notifyScanFinished(success, gen)
            }
        }
    }

    private suspend fun runSingleCycle(
        gen: Int,
        appCtx: Context,
        rawLinks: List<String>,
        localFiles: List<ImportedTextSource>,
        preserveExistingResults: Boolean = false,
    ) {
        val settings = _state.value.settings
        val rawUniqueLines = LinkedHashSet<String>()

        // Load imported local .txt config files first
        if (localFiles.isNotEmpty()) {
            val base = importedDir?.let { runCatching { it.canonicalFile }.getOrNull() }
            withContext(Dispatchers.IO) {
                for (src in localFiles) {
                    if (!isScanActive(gen)) break
                    val f = runCatching { File(src.filePath).canonicalFile }.getOrNull() ?: continue
                    if (base != null && f.parentFile == base && f.exists() && f.isFile) {
                        val content = runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("")
                        val extracted = SubParser.extractConfigLines(content)
                        rawUniqueLines.addAll(extracted)
                        appendLog("Loaded ${extracted.size} lines from ${src.fileName}", LogLevel.INFO)
                    }
                }
            }
        }
        if (!isScanActive(gen)) return

        val subUrls = if (rawLinks.isNotEmpty()) {
            fetcher.normalizeSubUrls(rawLinks) { msg, lvl -> appendLog(msg, lvl) }
        } else {
            emptyList()
        }
        if (!isScanActive(gen)) return

        if (subUrls.isEmpty() && rawUniqueLines.isEmpty()) {
            if (preserveExistingResults) {
                appendLog("Auto-scan skipped: no reachable sources right now · previous results kept.", LogLevel.WARN)
                _state.update { it.copy(stage = ScanStage.DONE, progress = 1f) }
            } else {
                appendLog("No reachable subscription URLs or local configs found.", LogLevel.ERR)
                _state.update { it.copy(stage = ScanStage.ERROR, progress = 0.05f) }
            }
            return
        }

        _state.update { it.copy(progress = 0.05f) }

        if (subUrls.isNotEmpty()) {
            ScanForegroundService.updateNotification(appCtx, "Fetching ${subUrls.size} sources…", 5, gen)

            val fetchSem = Semaphore(4)
            val fetchedDone = AtomicInteger(0)
            val totalUrls = subUrls.size
            val fetchedLists: List<List<String>> = coroutineScope {
                subUrls.map { url ->
                    async(Dispatchers.IO) {
                        fetchSem.withPermit {
                            if (!isScanActive(gen)) return@withPermit emptyList()
                            val list = fetcher.fetchConfigs(url) { msg, lvl -> appendLog(msg, lvl) }
                            val done = fetchedDone.incrementAndGet()
                            val frac = 0.05f + (done.toFloat() / totalUrls.coerceAtLeast(1)) * 0.11f
                            _state.update { it.copy(progress = frac) }
                            appendLog("Fetched ${list.size} lines ($done/$totalUrls) · ${SubFetcher.redactUrlForLog(url)}", LogLevel.INFO)
                            ScanForegroundService.updateNotification(
                                appCtx,
                                "Fetching $done/$totalUrls sources…",
                                (frac * 100).toInt(),
                            gen,
                            )
                            list
                        }
                    }
                }.awaitAll()
            }
            if (!isScanActive(gen)) return
            fetchedLists.forEach { rawUniqueLines.addAll(it) }
        }

        val allRawConfigs = rawUniqueLines.toList()
        if (allRawConfigs.isEmpty()) {
            appendLog(
                if (preserveExistingResults) "No config lines returned · previous results kept." else "No config lines returned from sources.",
                LogLevel.WARN,
            )
            _state.update { it.copy(stage = ScanStage.DONE, progress = 1f) }
            return
        }

        _state.update { it.copy(progress = 0.16f) }
        if (allRawConfigs.size > SubParser.MAX_EXTRACTED_CONFIGS) {
            appendLog(
                "Config list capped at ${SubParser.MAX_EXTRACTED_CONFIGS} unique configs " +
                    "(${allRawConfigs.size} lines fetched)",
                LogLevel.WARN,
            )
        }
        val uniqueTargets = withContext(Dispatchers.Default) {
            SubParser.deduplicate(
                rawConfigs = allRawConfigs,
                skipPrivateHosts = settings.skipPrivateHosts,
                onProgress = { done, total ->
                    val frac = 0.16f + (done.toFloat() / total.coerceAtLeast(1)) * 0.06f
                    _state.update { it.copy(progress = frac) }
                },
                isCancelled = { !isScanActive(gen) },
                onTruncated = {
                    appendLog(
                        "Unique configs capped at ${SubParser.MAX_EXTRACTED_CONFIGS}",
                        LogLevel.WARN,
                    )
                },
            )
        }
        if (!isScanActive(gen)) return

        _state.update {
            it.copy(
                totalParsed = if (preserveExistingResults && uniqueTargets.isEmpty()) it.totalParsed else uniqueTargets.size,
                progress = 0.22f,
                stage = ScanStage.TCP,
            )
        }
        appendLog("Parsed ${uniqueTargets.size} unique configs · Stage 1: TCP pre-check", LogLevel.OK)

        if (uniqueTargets.isEmpty()) {
            if (preserveExistingResults) appendLog("No new configs parsed · previous results kept.", LogLevel.WARN)
            _state.update { it.copy(stage = ScanStage.DONE, progress = 1f) }
            return
        }

        val scanStartMs = System.currentTimeMillis()
        // Stage 1: Deduplicated parallel DNS + fast async TCP pre-check
        val dnsCache = ConcurrentHashMap<String, String>()
        val uniqueDomains = uniqueTargets.asSequence()
            .map { it.details.host.trim().trim('[', ']') }
            .distinct()
            .filter { host ->
                if (isIpLiteral(host)) {
                    dnsCache[host] = host
                    false
                } else {
                    true
                }
            }
            .toList()
        if (uniqueDomains.isNotEmpty()) {
            val dnsSem = Semaphore(48)
            coroutineScope {
                uniqueDomains.map { host ->
                    async(Dispatchers.IO) {
                        dnsSem.withPermit {
                            if (isScanActive(gen)) resolveHostIpv4(host, dnsCache)
                        }
                    }
                }.awaitAll()
            }
        }
        if (!isScanActive(gen)) return

        val sem = Semaphore(settings.concurrency.coerceIn(20, 160))
        val checkedCount = AtomicInteger(0)
        val reachableCount = AtomicInteger(0)
        val total = uniqueTargets.size

        val candidates: List<ParsedNode> = coroutineScope {
            uniqueTargets.map { node ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        if (!isScanActive(gen)) return@withPermit null
                        val hostKey = node.details.host.trim().trim('[', ']')
                        val ip = dnsCache[hostKey] ?: resolveHostIpv4(hostKey, dnsCache)
                        val result = if (ip.isNotEmpty()) {
                            val ping = if (node.details.protocol == "hysteria2") {
                                // UDP/QUIC cannot be TCP-probed, so the TCP
                                // delay is unknown. tcpPingMs is only used to
                                // order candidates for stage 2, so unknown
                                // sorts last instead of faking a 1 ms ping
                                // that put every Hysteria2 node first.
                                Int.MAX_VALUE
                            } else {
                                tcpConnectPingMs(ip, node.details.port, timeoutMs = TCP_TIMEOUT_MS)
                            }
                            if (ping != null) {
                                reachableCount.incrementAndGet()
                                node.copy(ip = ip, tcpPingMs = ping)
                            } else null
                        } else null

                        val c = checkedCount.incrementAndGet()
                        if (c % 25 == 0 || c == total) {
                            val frac = 0.22f + (c.toFloat() / total.coerceAtLeast(1)) * 0.28f
                            val reach = reachableCount.get()
                            _state.update {
                                it.copy(
                                    checkedPrecheck = c,
                                    tcpReachable = if (preserveExistingResults && reach == 0) it.tcpReachable else reach,
                                    progress = frac,
                                )
                            }
                            ScanForegroundService.updateNotification(
                                appCtx,
                                "TCP check $c/$total · $reach reachable",
                                (frac * 100).toInt(),
                            gen,
                            )
                        }
                        result
                    }
                }
            }.awaitAll().filterNotNull().let { reachable ->
                        // Hysteria2 (UDP) has no TCP delay; sorting unknown
                        // last pushed often-fastest UDP exits into the final
                        // batches, so they were missing when connecting.
                        // Interleave them evenly among TCP-ranked candidates
                        // (ordering only; no fake delay is displayed).
                        val known = reachable.filter { it.tcpPingMs != Int.MAX_VALUE }
                            .sortedBy { it.tcpPingMs }
                        val unknown = reachable.filter { it.tcpPingMs == Int.MAX_VALUE }
                        if (unknown.isEmpty() || known.isEmpty()) {
                            known + unknown
                        } else {
                            val merged = ArrayList<ParsedNode>(reachable.size)
                            val step = (known.size.toFloat() / unknown.size).coerceAtLeast(1f)
                            var nextUnknownAt = step
                            var ui = 0
                            known.forEachIndexed { idx, node ->
                                merged.add(node)
                                while (ui < unknown.size && idx + 1 >= nextUnknownAt) {
                                    merged.add(unknown[ui++])
                                    nextUnknownAt += step
                                }
                            }
                            while (ui < unknown.size) merged.add(unknown[ui++])
                            merged
                        }
                    }
        }

        val tcpSec = (System.currentTimeMillis() - scanStartMs) / 1000L
        appendLog("TCP done in ${tcpSec}s: ${candidates.size}/$total reachable · Stage 2: Xray verify", LogLevel.OK)
        if (candidates.isEmpty() || !isScanActive(gen)) {
            if (isScanActive(gen) && preserveExistingResults) {
                appendLog("No reachable TCP hosts · previous results kept.", LogLevel.WARN)
            }
            _state.update { it.copy(stage = if (!isScanActive(gen)) ScanStage.STOPPED else ScanStage.DONE, progress = 1f) }
            return
        }

        // Stage 2: High-concurrency Xray-core tunnel + fail-fast HTTPS Exit-IP verification
        _state.update { it.copy(stage = ScanStage.XRAY, progress = 0.50f, tcpReachable = candidates.size) }
        val verifiedAll = ArrayList<VerifiedNode>()
        val verifiedLock = Any()
        val lastUiPushMs = java.util.concurrent.atomic.AtomicLong(0L)
        val liveDoneCount = AtomicInteger(0)
        val batchSize = settings.concurrency.coerceIn(40, XRAY_BATCH_SIZE)
        val batches = candidates.chunked(batchSize)
        var doneCandidates = 0
        val errorBudget = AtomicInteger(8)

        for (batch in batches) {
            if (!isScanActive(gen)) return
            val okNodes = xrayEngine.testBatch(
                candidates = batch,
                timeoutSec = settings.timeoutSec,
                allowInsecure = settings.allowInsecureTls,
                isCancelled = { !isScanActive(gen) },
                onDiagnostic = { msg, lvl -> appendLog(msg, lvl) },
                errorBudget = errorBudget,
                delayMode = settings.delayTestMode,
                delayType = settings.delayTestType,
                onNodeVerified = { verified ->
                    val snapshotGroups = synchronized(verifiedLock) {
                        verifiedAll.add(verified)
                        if (preserveExistingResults) {
                            null
                        } else {
                            val now = System.currentTimeMillis()
                            val prev = lastUiPushMs.get()
                            if (now - prev >= 300L) {
                                lastUiPushMs.set(now)
                                ResultsExporter.groupByExitIp(verifiedAll)
                            } else {
                                null
                            }
                        }
                    }
                    if (snapshotGroups != null) {
                        val ts = ResultsExporter.nowTimestamp()
                        _state.update { it.copy(countries = snapshotGroups, lastUpdatedAt = ts) }
                    }
                },
                onNodeDone = {
                    val d = liveDoneCount.incrementAndGet().coerceAtMost(candidates.size)
                    if (d % 5 == 0 || d == candidates.size) {
                        val frac = 0.50f + (d.toFloat() / candidates.size.coerceAtLeast(1)) * 0.50f
                        _state.update { it.copy(xrayChecked = d, progress = frac) }
                    }
                },
            )
            doneCandidates += batch.size
            liveDoneCount.set(doneCandidates)
            val groupsSnapshot = synchronized(verifiedLock) {
                if (okNodes.isNotEmpty() || verifiedAll.isNotEmpty()) {
                    ResultsExporter.groupByExitIp(verifiedAll)
                } else {
                    emptyList()
                }
            }
            if (!preserveExistingResults && groupsSnapshot.isNotEmpty()) {
                val ts = ResultsExporter.nowTimestamp()
                _state.update { it.copy(countries = groupsSnapshot, lastUpdatedAt = ts) }
                exportsDir?.let { dir ->
                    withContext(Dispatchers.IO) { ResultsExporter.writeToAppExports(dir, groupsSnapshot) }
                }
                persistLastScanAsync(groupsSnapshot, ts, uniqueTargets.size, candidates.size)
            }
            val frac = 0.50f + (doneCandidates.toFloat() / candidates.size.coerceAtLeast(1)) * 0.50f
            val uniq = if (preserveExistingResults) groupsSnapshot.sumOf { it.count } else _state.value.workingCount
            _state.update { it.copy(xrayChecked = doneCandidates, progress = frac) }
            appendLog("Xray $doneCandidates/${candidates.size} · $uniq unique Exit IPs", LogLevel.INFO)
            ScanForegroundService.updateNotification(
                appCtx,
                "Xray $doneCandidates/${candidates.size} · $uniq working",
                (frac * 100).toInt(),
            gen,
            )
        }

        val elapsedSec = (System.currentTimeMillis() - scanStartMs) / 1000L
        val finalGroups = synchronized(verifiedLock) {
            if (verifiedAll.isNotEmpty()) ResultsExporter.groupByExitIp(verifiedAll) else emptyList()
        }
        if (finalGroups.isNotEmpty()) {
            val ts = ResultsExporter.nowTimestamp()
            _state.update {
                it.copy(
                    countries = finalGroups,
                    lastUpdatedAt = ts,
                    totalParsed = uniqueTargets.size,
                    tcpReachable = candidates.size,
                    stage = ScanStage.DONE,
                    progress = 1f,
                )
            }
            exportsDir?.let { dir ->
                withContext(Dispatchers.IO) { ResultsExporter.writeToAppExports(dir, finalGroups) }
            }
            persistLastScanAsync(finalGroups, ts, uniqueTargets.size, candidates.size)
            val finalCount = finalGroups.sumOf { it.count }
            val countryCount = finalGroups.size
            appendLog("Complete in ${elapsedSec}s: $finalCount unique Exit IPs across $countryCount countries", LogLevel.OK)
        } else {
            _state.update { it.copy(stage = ScanStage.DONE, progress = 1f) }
            if (preserveExistingResults) {
                appendLog("Complete in ${elapsedSec}s: 0 new Exit IPs · previous results kept.", LogLevel.WARN)
            } else {
                appendLog("Complete in ${elapsedSec}s: 0 unique Exit IPs across 0 countries", LogLevel.OK)
            }
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        val h = host.trim()
        if (h.isEmpty()) return false
        if (":" in h) return h.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        val parts = h.split('.')
        return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.toIntOrNull()?.let { it in 0..255 } == true }
    }

    private fun resolveHostIpv4(host: String, cache: ConcurrentHashMap<String, String>): String {
        cache[host]?.let { return it }
        val ip = runCatching {
            val all = InetAddress.getAllByName(host)
            (all.firstOrNull { it is Inet4Address } ?: all.firstOrNull())?.hostAddress.orEmpty()
        }.getOrDefault("")
        if (ip.isNotEmpty()) cache[host] = ip
        return ip
    }

    /**
     * Stage-1 pre-check delay: one direct TCP handshake (SYN -> SYN/ACK) to
     * the server, excluding DNS because [ip] is already resolved. This only
     * orders candidates for the Xray stage; it is not the displayed tunnel
     * delay, which GeoProbe measures as warm HTTPS TTFB through the tunnel.
     * Rounded to the nearest millisecond instead of truncated.
     */
    private fun tcpConnectPingMs(ip: String, port: Int, timeoutMs: Int): Int? {
        val startNs = System.nanoTime()
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, port), timeoutMs)
            }
            val elapsedNs = (System.nanoTime() - startNs).coerceAtLeast(0L)
            ((elapsedNs + 500_000L) / 1_000_000L).toInt().coerceAtLeast(1)
        } catch (_: Exception) {
            null
        }
    }

    private fun shortUrl(url: String): String {
        return url.removePrefix("https://").removePrefix("http://").let {
            if (it.length > 48) it.take(45) + "…" else it
        }
    }

    private fun appendLog(message: String, level: LogLevel) {
        // Subscription URLs carry tokens in path/query: never log them raw,
        // wherever the message was built.
        val entry = LogEntry(
            timestamp = nowTimeString(),
            message = SubFetcher.redactUrlsInText(message),
            level = level,
        )
        _state.update { st ->
            val next = (st.logs + entry).let { if (it.size > MAX_LOGS) it.takeLast(MAX_LOGS) else it }
            st.copy(logs = next)
        }
    }
}
