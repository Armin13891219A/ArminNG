package app.subscanner.android.scan

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.CountryGroup
import app.subscanner.android.core.DEFAULT_LINKS
import app.subscanner.android.core.DelayTestMode
import app.subscanner.android.core.DelayTestType
import app.subscanner.android.core.ImportDetector
import app.subscanner.android.core.ImportKind
import app.subscanner.android.core.ImportedTextSource
import app.subscanner.android.core.LogEntry
import app.subscanner.android.core.LogLevel
import app.subscanner.android.core.ParsedNode
import app.subscanner.android.core.ResultsExporter
import app.subscanner.android.core.ScanSettings
import app.subscanner.android.core.ScanStage
import app.subscanner.android.core.ScanUiState
import app.subscanner.android.core.SecureStore
import app.subscanner.android.core.SubFetcher
import app.subscanner.android.core.SubParser
import app.subscanner.android.core.ThemeMode
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.EngineSupport
import app.subscanner.android.core.MihomoEngine
import app.subscanner.android.core.VpnEngine
import app.subscanner.android.core.XrayEngine
import app.subscanner.android.core.PASTED_SOURCE_ID
import app.subscanner.android.core.mapVerifiedNodesToSources
import app.subscanner.android.core.mergePastedSources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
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
    private const val KEY_SUB_AUTO_UPDATE_INTERVAL = "sub_auto_update_interval"
    private const val KEY_LAST_SUB_AUTO_UPDATE_AT = "last_sub_auto_update_at_ms"
    private const val MAX_LOGS = 260
    private const val MAX_IMPORT_BYTES = 6 * 1024 * 1024
    private const val MAX_PRIVATE_SUB_CONFIGS = 500
    // Ordering hint only (never a filter): generous enough for slow-but-alive
    // nodes to answer, and failures still continue to real engine probing.
    private const val TCP_TIMEOUT_MS = 3000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fetcher = SubFetcher()
    private val xrayEngine = XrayEngine()
    private val pinProbeEngine = XrayEngine()
    // mihomo scanner cores, created in init (need a Context for the binary path)
    @Volatile private var mihomoEngine: MihomoEngine? = null
    @Volatile private var pinMihomoEngine: MihomoEngine? = null
    // Serializes all pin/sub/file batches on pinProbeEngine so overlapping probes
    // cannot overwrite XrayEngine.activeController or race each other's loops.
    private val pinProbeMutex = Mutex()
    // One routed engine batch at a time across Scan All and manual
    // pin/sub/file probes, so they never contend for CPU/network or
    // distort each other's measured delay.
    private val engineProbeMutex = Mutex()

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

    /** When the last entry-triggered scan started in this process; 0 = never. */
    @Volatile
    private var lastEntryScanStartedAtMs = 0L

    /** Serializes autoStartOnLaunch so two relaunches cannot double-start. */
    private val autoScanLock = Any()

    @Volatile
    private var cancelRequested = false

    @Volatile
    private var appContext: Context? = null

    private val scanLock = Any()
    private val scanGeneration = AtomicInteger(0)
    private val initLock = Any()

    /** Per-source probe generations: stale probes never write results. */
    private val probeGenerations = ConcurrentHashMap<String, AtomicInteger>()

    /** Per-sub refresh generations: stale refreshes never overwrite newer. */
    private val refreshGenerations = ConcurrentHashMap<String, AtomicInteger>()

    private fun isScanActive(gen: Int): Boolean =
        !cancelRequested && gen == scanGeneration.get()

    private fun isFa(): Boolean = _state.value.settings.language == AppLanguage.FA

    private val scanFinishedListeners = mutableListOf<Pair<Int, (Boolean) -> Unit>>()

    private fun notifyScanFinished(success: Boolean, gen: Int) {
        val listeners = synchronized(scanLock) {
            val mine = scanFinishedListeners.filter { it.first == gen }
            scanFinishedListeners.removeAll(mine)
            mine
        }
        listeners.forEach { (_, listener) -> runCatching { listener(success) } }
    }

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
        mihomoEngine = MihomoEngine(appCtx)
        pinMihomoEngine = MihomoEngine(appCtx, "pin-scan")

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

        val savedAutoFailover = if (!p.getBoolean(KEY_AUTO_FAILOVER_DEFAULT_OFF_V123, false)) {
            p.edit()
                .putBoolean(KEY_AUTO_FAILOVER, false)
                .putBoolean(KEY_AUTO_FAILOVER_DEFAULT_OFF_V123, true)
                .apply()
            false
        } else {
            p.getBoolean(KEY_AUTO_FAILOVER, false)
        }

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
            subAutoUpdateInterval = runCatching {
                app.subscanner.android.core.SubAutoUpdateInterval.valueOf(
                    p.getString(KEY_SUB_AUTO_UPDATE_INTERVAL, app.subscanner.android.core.SubAutoUpdateInterval.DAILY.name)
                        ?: app.subscanner.android.core.SubAutoUpdateInterval.DAILY.name,
                )
            }.getOrDefault(app.subscanner.android.core.SubAutoUpdateInterval.DAILY),
        ).normalized()

        val savedLinks = app.subscanner.android.core.migrateDefaultLinks(
            SecureStore.getStringAndMigrate(p, KEY_LINKS, DEFAULT_LINKS),
        )
        val loadedSubs = loadPrivateSubs(p)
        val migratedSubs = app.subscanner.android.core.migrateScanLinksToSubs(savedLinks, loadedSubs)
        val privateSubs = loadedSubs + migratedSubs
        if (migratedSubs.isNotEmpty() && !SecureStore.hasDecryptFailure(KEY_PRIVATE_SUBS)) {
            savePrivateSubs(privateSubs)
            if (!SecureStore.hasDecryptFailure(KEY_LINKS)) {
                SecureStore.putString(p, KEY_LINKS, "")
            }
        }
        val loadedImported = loadImportedFiles(p, impDir)
        // 1.5.0 migration: fold every paste-created section into the
        // single «Pasted» section, configs unioned, nothing lost.
        val (imported, foldedPasted) = mergePastedSources(loadedImported)
        if (foldedPasted.isNotEmpty()) {
            val merged = imported.first { it.id == PASTED_SOURCE_ID }
            runCatching {
                File(merged.filePath).writeText(
                    merged.cachedConfigs.joinToString("\n"),
                    Charsets.UTF_8,
                )
            }
            saveImportedFiles(imported)
            deleteImportedSourceFiles(
                foldedPasted.filter { it.filePath != merged.filePath },
            )
            appendLog(
                "Merged ${foldedPasted.size} pasted section(s) into one " +
                    "(${merged.configCount} configs)",
                LogLevel.OK,
            )
        }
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
        if (SecureStore.hasDecryptFailure(KEY_LINKS) ||
            SecureStore.hasDecryptFailure(KEY_PRIVATE_SUBS) ||
            SecureStore.hasDecryptFailure(KEY_PINNED_NODES)
        ) {
            appendLog(
                "Warning: Android Keystore could not decrypt saved vault; existing encrypted data was preserved.",
                LogLevel.WARN,
            )
        }
        if (cachedScan != null && cachedScan.countries.isNotEmpty()) {
            val n = cachedScan.countries.sumOf { it.count }
            appendLog("Restored $n verified configs across ${cachedScan.countries.size} countries from last scan", LogLevel.INFO)
        }
    }

    /**
     * Routes a probe batch to the engine that can actually run each node:
     * mihomo-only protocols always go to mihomo; shared protocols go to
     * mihomo when it is the selected engine, else Xray. Nothing is
     * silently skipped — every candidate is tested by a real core.
     */
    private suspend fun testBatchRouted(
        candidates: List<ParsedNode>,
        timeoutSec: Int,
        isCancelled: () -> Boolean,
        onDiagnostic: ((String, LogLevel) -> Unit)? = null,
        errorBudget: java.util.concurrent.atomic.AtomicInteger? = null,
        onNodeVerified: ((VerifiedNode) -> Unit)? = null,
        onNodeDone: (() -> Unit)? = null,
        pinProbe: Boolean = false,
    ): List<VerifiedNode> = engineProbeMutex.withLock {
        if (isCancelled()) {
            repeat(candidates.size) { onNodeDone?.invoke() }
            emptyList()
        } else {
            testBatchRoutedLocked(
                candidates, timeoutSec, isCancelled, onDiagnostic,
                errorBudget, onNodeVerified, onNodeDone, pinProbe,
            )
        }
    }

    private suspend fun testBatchRoutedLocked(
        candidates: List<ParsedNode>,
        timeoutSec: Int,
        isCancelled: () -> Boolean,
        onDiagnostic: ((String, LogLevel) -> Unit)? = null,
        errorBudget: java.util.concurrent.atomic.AtomicInteger? = null,
        onNodeVerified: ((VerifiedNode) -> Unit)? = null,
        onNodeDone: (() -> Unit)? = null,
        pinProbe: Boolean = false,
    ): List<VerifiedNode> {
        val settings = _state.value.settings
        val (mihomoNodes, xrayNodes) = candidates.partition { node ->
            EngineSupport.effectiveEngine(settings.vpnEngine, node.details) == VpnEngine.MIHOMO
        }
        val out = ArrayList<VerifiedNode>()
        if (xrayNodes.isNotEmpty()) {
            val engine = if (pinProbe) pinProbeEngine else xrayEngine
            out += engine.testBatch(
                candidates = xrayNodes,
                timeoutSec = timeoutSec,
                allowInsecure = false,
                isCancelled = isCancelled,
                onDiagnostic = onDiagnostic,
                errorBudget = errorBudget,
                onNodeVerified = onNodeVerified,
                onNodeDone = onNodeDone,
                delayMode = settings.delayTestMode,
                delayType = settings.delayTestType,
            )
        }
        if (mihomoNodes.isNotEmpty()) {
            val engine = if (pinProbe) pinMihomoEngine else mihomoEngine
            if (engine == null) {
                repeat(mihomoNodes.size) { onNodeDone?.invoke() }
                onDiagnostic?.invoke("mihomo engine unavailable (not initialized)", LogLevel.ERR)
            } else {
                out += engine.testBatch(
                    candidates = mihomoNodes,
                    timeoutSec = timeoutSec,
                    isCancelled = isCancelled,
                    onDiagnostic = onDiagnostic,
                    errorBudget = errorBudget,
                    onNodeVerified = onNodeVerified,
                    onNodeDone = onNodeDone,
                    delayMode = settings.delayTestMode,
                    delayType = settings.delayTestType,
                )
            }
        }
        return out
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
                val verified = pinProbeMutex.withLock {
                    testBatchRouted(
                        candidates = listOf(parsed),
                        timeoutSec = maxOf(_state.value.settings.timeoutSec, 7),
                        isCancelled = { false },
                        onDiagnostic = { msg, lvl -> appendLog(msg, lvl) },
                        pinProbe = true,
                    ).firstOrNull()
                }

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
            try {
                val idByDedup = parseable.associate { (id, node) -> node.details.dedupKey() to id }
                val batchSize = _state.value.settings.batchTestConcurrency.coerceIn(1, 32)
                pinProbeMutex.withLock {
                    for (chunk in parseable.map { it.second }.chunked(batchSize)) {
                        testBatchRouted(
                            candidates = chunk,
                            timeoutSec = timeoutSec,
                            isCancelled = { false },
                            onDiagnostic = { msg, lvl -> appendLog(msg, lvl) },
                            pinProbe = true,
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
                }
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
        val raw = SecureStore.getStringAndMigrate(p, KEY_PINNED_NODES, "").ifEmpty { return emptyList() }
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
        prefs?.let { SecureStore.putString(it, KEY_PINNED_NODES, arr.toString()) }
    }

    fun getExportsDir(): File? = exportsDir

    fun renamePrivateSub(id: String, newName: String) {
        val clean = newName.trim().take(60)
        if (clean.isEmpty()) return
        val next = _state.value.privateSubs.map {
            if (it.id == id) it.copy(name = clean, nameCustomized = true) else it
        }
        savePrivateSubs(next)
        _state.update { it.copy(privateSubs = next) }
    }

    fun renameImportedFile(id: String, newName: String) {
        val clean = newName.trim().take(60)
        val next = _state.value.importedFiles.map {
            if (it.id == id) it.copy(customName = clean) else it
        }
        saveImportedFiles(next)
        _state.update { it.copy(importedFiles = next) }
    }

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
            // All manual pastes land in the ONE «Pasted» section
            // (1.5.0) — never a new sub-like section per paste.
            val created = runCatching {
                val existing = _state.value.importedFiles
                    .firstOrNull { it.id == PASTED_SOURCE_ID }
                val union = LinkedHashSet<String>()
                existing?.let { union.addAll(it.cachedConfigs) }
                union.addAll(extracted)
                val configs = union.take(MAX_PRIVATE_SUB_CONFIGS)
                val target = existing?.let { File(it.filePath) }
                    ?: File(dir, "$PASTED_SOURCE_ID.txt")
                target.writeText(configs.joinToString("\n"), Charsets.UTF_8)
                (existing ?: ImportedTextSource(
                    id = PASTED_SOURCE_ID,
                    fileName = "Pasted configs",
                    filePath = target.absolutePath,
                    configCount = configs.size,
                    addedAt = nowTimeString(),
                    origin = "paste",
                )).copy(
                    filePath = target.absolutePath,
                    configCount = configs.size,
                    cachedConfigs = configs,
                )
            }.getOrNull()
            if (created != null) {
                val next = _state.value.importedFiles
                    .filterNot { it.id == PASTED_SOURCE_ID } + created
                saveImportedFiles(next)
                _state.update { it.copy(importedFiles = next) }
                appendLog(
                    "Pasted ${extracted.size} configs into the Pasted section " +
                        "(${created.configCount} total)",
                    LogLevel.OK,
                )
                probeImportedFileConfigs(created.id)
            }
            withContext(Dispatchers.Main) { onDone?.invoke(created) }
        }
    }

    /**
     * Imports config links found in a Telegram post directly into
     * the single «Pasted» section (1.5.2). Reports (added, duplicates)
     * so the UI can toast exactly what happened.
     */
    fun importConfigsFromPost(
        rawText: String,
        onDone: (added: Int, duplicates: Int) -> Unit,
    ) {
        val extracted = ImportDetector.detect(rawText).configLines
        if (extracted.isEmpty()) {
            onDone(0, 0)
            return
        }
        val existing = _state.value.importedFiles
            .firstOrNull { it.id == PASTED_SOURCE_ID }
            ?.cachedConfigs?.toSet().orEmpty()
        val duplicates = extracted.count { it in existing }
        addPastedConfigsAsSub("Pasted configs", extracted.joinToString("\n")) {
            onDone(extracted.size - duplicates, duplicates)
        }
    }

    /**
     * Deletes one config from the «Pasted» section (persisted to its
     * file; the section itself disappears when it becomes empty).
     */
    fun removePastedConfig(rawConfig: String) {
        val section = _state.value.importedFiles
            .firstOrNull { it.id == PASTED_SOURCE_ID } ?: return
        val remaining = section.cachedConfigs.filterNot { it == rawConfig }
        if (remaining.size == section.cachedConfigs.size) return
        val dedupKey = SubParser.parseConfig(rawConfig)?.dedupKey()
        scope.launch(Dispatchers.IO) {
            runCatching {
                val target = File(section.filePath)
                if (remaining.isEmpty()) {
                    target.delete()
                } else {
                    target.writeText(remaining.joinToString("\n"), Charsets.UTF_8)
                }
            }
        }
        val next = if (remaining.isEmpty()) {
            _state.value.importedFiles.filterNot { it.id == PASTED_SOURCE_ID }
        } else {
            _state.value.importedFiles.map {
                if (it.id == PASTED_SOURCE_ID) {
                    it.copy(
                        configCount = remaining.size,
                        cachedConfigs = remaining,
                    )
                } else {
                    it
                }
            }
        }
        saveImportedFiles(next)
        _state.update { st ->
            val results = st.privateSubNodeResults[PASTED_SOURCE_ID]
            st.copy(
                importedFiles = next,
                privateSubNodeResults = if (results != null && dedupKey != null) {
                    st.privateSubNodeResults +
                        (PASTED_SOURCE_ID to (results - dedupKey))
                } else {
                    st.privateSubNodeResults
                },
            )
        }
        appendLog("Removed one config from the Pasted section", LogLevel.INFO)
    }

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
                withContext(Dispatchers.Main) { onDone?.invoke(null) }
                return@launch
            }
            var updatedItem: app.subscanner.android.core.PrivateSub? = null
            var toSave: List<app.subscanner.android.core.PrivateSub>? = null
            val cappedCount = minOf(res.configs.size, MAX_PRIVATE_SUB_CONFIGS)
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
                                configCount = cappedCount,
                                cachedConfigs = res.configs.take(MAX_PRIVATE_SUB_CONFIGS),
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
                if (res.configs.size > MAX_PRIVATE_SUB_CONFIGS) {
                    appendLog(
                        "Private sub refreshed: ${updatedItem?.name ?: target.name} (kept $MAX_PRIVATE_SUB_CONFIGS of ${res.configs.size} configs)",
                        LogLevel.WARN,
                    )
                } else {
                    appendLog("Private sub refreshed: ${updatedItem?.name ?: target.name} (${res.configs.size} configs)", LogLevel.OK)
                }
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
        // Same candidate preparation as Scan All (parse + dedup + private-host
        // policy + buildability), so manual and global scans test the same set.
        val parseable = SubParser.deduplicate(
            rawConfigs = configs,
            skipPrivateHosts = _state.value.settings.skipPrivateHosts,
        )
        val probeGen = probeGenerations
            .computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
        if (parseable.isEmpty()) {
            _state.update {
                it.copy(privateSubNodeResults = it.privateSubNodeResults + (id to emptyMap()))
            }
            onFinished?.invoke(0, 0)
            return
        }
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
            try {
                val batchSize = _state.value.settings.batchTestConcurrency.coerceIn(1, 32)
                pinProbeMutex.withLock {
                    for (chunk in parseable.chunked(batchSize)) {
                        if (probeGen != probeGenerations[id]?.get()) break
                        testBatchRouted(
                            candidates = chunk,
                            timeoutSec = timeoutSec,
                            isCancelled = { probeGen != probeGenerations[id]?.get() },
                            onDiagnostic = { msg, lvl -> appendLog(msg, lvl) },
                            pinProbe = true,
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
                }
                if (probeGen == probeGenerations[id]?.get()) {
                    appendLog("Source scan complete: ${found.size}/${parseable.size} reachable ($displayName)", LogLevel.OK)
                }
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
        val raw = SecureStore.getStringAndMigrate(p, KEY_PRIVATE_SUBS, "").ifEmpty { return emptyList() }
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
            item.cachedConfigs.take(MAX_PRIVATE_SUB_CONFIGS).forEach { cfgsArr.put(it) }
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
        prefs?.let { SecureStore.putString(it, KEY_PRIVATE_SUBS, arr.toString()) }
    }

    fun buildBackupPayload(): app.subscanner.android.core.BackupManager.BackupPayload {
        val st = _state.value
        val imported = st.importedFiles.mapNotNull { src ->
            val text = readImportedSourceText(src)
                ?: src.cachedConfigs.joinToString("\n")
            if (text.isBlank()) {
                null
            } else {
                app.subscanner.android.core.BackupManager.ImportedSourceBackup(
                    name = src.displayName,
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
            telegramJson =
                app.subscanner.android.core.TelegramFeedRepository
                    .exportTelegramBackupJson(),
        )
    }

    private const val MAX_BACKUP_IMPORTED_CHARS = 2 * 1024 * 1024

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
        val restoredSubs = payload.privateSubs +
            app.subscanner.android.core.migrateScanLinksToSubs(payload.linksText, payload.privateSubs)
        savePrivateSubs(restoredSubs)
        savePinnedNodes(payload.pinnedNodes)
        updateSettings { payload.settings }
        app.subscanner.android.core.TelegramFeedRepository
            .applyTelegramBackupJson(payload.telegramJson)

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
                    cachedConfigs = extracted.take(MAX_PRIVATE_SUB_CONFIGS),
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
                        cachedConfigs = extracted.take(MAX_PRIVATE_SUB_CONFIGS),
                    )
                    val next = _state.value.importedFiles + imported
                    saveImportedFiles(next)
                    _state.update { it.copy(importedFiles = next) }
                    appendLog(
                        "Imported ${imported.configCount} configs from ${imported.fileName} (${detection.kind.name.lowercase()})",
                        LogLevel.OK,
                    )
                    outcome = outcome.copy(source = imported)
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
                            SubParser.extractConfigLines(f.readText(Charsets.UTF_8)).take(MAX_PRIVATE_SUB_CONFIGS)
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
            ?.putString(KEY_SUB_AUTO_UPDATE_INTERVAL, next.subAutoUpdateInterval.name)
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

    private fun cancelAllSourceProbes() {
        probeGenerations.values.forEach { it.incrementAndGet() }
        pinProbeEngine.stopActive()
        pinMihomoEngine?.stopActive()
        _state.update { it.copy(probingSubIds = emptySet()) }
    }

    /**
     * On every app entry, scan the configs already on the device.
     * Only refreshing subscription contents is gated by the configured
     * update interval (default daily). When an update is due, fetch
     * first and then scan the refreshed configs; otherwise scan cached
     * subscription configs plus local/pasted sources without fetching.
     * Manual Scan All always updates, scans, and resets the update clock.
     */
    fun autoStartOnLaunch(context: Context) {
        init(context)
        synchronized(autoScanLock) {
            val nowMs = System.currentTimeMillis()
            if (!AutoScanPolicy.shouldScanOnEntry(
                    nowMs = nowMs,
                    lastEntryScanStartedAtMs = lastEntryScanStartedAtMs,
                    isRunning = _state.value.isRunning,
                )
            ) return
            val links = _state.value.privateSubs.map { it.url }.distinct()
            val localFiles = _state.value.importedFiles
            if (links.isEmpty() && localFiles.isEmpty()) return
            val updateDue = AutoScanPolicy.shouldUpdateSubscriptions(
                nowMs = nowMs,
                interval = _state.value.settings.subAutoUpdateInterval,
                lastAutoUpdateAtMs = prefs?.getLong(KEY_LAST_SUB_AUTO_UPDATE_AT, 0L) ?: 0L,
            )
            appendLog(
                if (updateDue) {
                    "App entry: subscription update interval elapsed; updating subscriptions, then scanning…"
                } else {
                    "App entry: scanning existing configs; subscription update interval has not elapsed."
                },
                LogLevel.INFO,
            )
            // Single unified scan covers both Countries and every sub/file card.
            // startScan itself refuses a second concurrent run.
            if (!startScan(
                    context,
                    preserveExistingResults = true,
                    updateSubscriptions = updateDue,
                )
            ) return
            lastEntryScanStartedAtMs = nowMs
            if (updateDue) {
                // Refresh private sub quota/expiry metadata only (no duplicate ping queue).
                _state.value.privateSubs.forEach { sub ->
                    refreshPrivateSub(sub.id)
                }
            }
        }
    }

    fun startScan(
        context: Context,
        preserveExistingResults: Boolean = false,
        singleCycle: Boolean = false,
        updateSubscriptions: Boolean = true,
        onFinished: ((Boolean) -> Unit)? = null,
    ): Boolean {
        init(context)
        val subsSnapshot = _state.value.privateSubs
        val links = subsSnapshot.map { it.url }.distinct()
        val localFiles = _state.value.importedFiles
        var gen = -1
        var job: Job? = null
        synchronized(scanLock) {
            val active = scanJob?.let { !it.isCompleted } == true
            if (active) {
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
                // Cancel any leftover manual single-source probes so one unified run owns all badges.
                cancelAllSourceProbes()
                val activeSourceIds = (subsSnapshot.map { it.id } + localFiles.map { it.id }).toSet()
                _state.update { it.copy(isRunning = true, probingSubIds = activeSourceIds) }
                job = scope.launch(start = CoroutineStart.LAZY) {
                    runScanLoop(
                        gen, context.applicationContext,
                        if (updateSubscriptions) links else emptyList(),
                        localFiles,
                        preserveExistingResults, singleCycle,
                        subsSnapshot,
                        updateSubscriptions,
                    )
                }
                scanJob = job
            }
        }
        val claimedJob = job
        if (gen != -1 && claimedJob != null) {
            // Only a scan that actually refreshes subscriptions (manual
            // Scan All or a due entry update) resets the update clock.
            // Entry scans of existing configs must not postpone updates.
            if (updateSubscriptions) {
                prefs?.edit()?.putLong(KEY_LAST_SUB_AUTO_UPDATE_AT, System.currentTimeMillis())?.apply()
            }
        }
        if (gen == -1 || claimedJob == null) {
            appendLog("Add at least one subscription or .txt file.", LogLevel.WARN)
            onFinished?.invoke(false)
            return false
        }
        ScanForegroundService.start(context, gen)
        claimedJob.start()
        return true
    }

    fun stopScan() {
        val stoppedGen: Int
        val job: Job?
        synchronized(scanLock) {
            stoppedGen = scanGeneration.get()
            scanGeneration.incrementAndGet()
            cancelRequested = true
            job = scanJob
            scanJob = null
            xrayEngine.stopActive()
            mihomoEngine?.stopActive()
            cancelAllSourceProbes()
            val hadResults = _state.value.countries.isNotEmpty()
            _state.update {
                it.copy(
                    isRunning = false,
                    probingSubIds = emptySet(),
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
        privateSubs: List<app.subscanner.android.core.PrivateSub> = emptyList(),
        updateSubscriptions: Boolean = true,
    ) {
        val activeSourceIds = (privateSubs.map { it.id } + localFiles.map { it.id }).toSet()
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
                        probingSubIds = activeSourceIds,
                        privateSubNodeResults = if (keepOld) {
                            it.privateSubNodeResults
                        } else {
                            it.privateSubNodeResults - activeSourceIds
                        },
                        logs = if (cycle == 1 && !preserveExistingResults) emptyList() else it.logs,
                    )
                }
                appendLog("Cycle #$cycle · Resolving sources", LogLevel.INFO)
                ScanForegroundService.updateNotification(
                    appCtx,
                    if (isFa()) "در حال دریافت منابع…" else "Fetching sources…",
                    5,
                    gen,
                )

                try {
                    runSingleCycle(
                        gen, appCtx, rawLinks, localFiles,
                        preserveExistingResults = keepOld,
                        privateSubs = privateSubs,
                        updateSubscriptions = updateSubscriptions,
                    )
                } finally {
                    if (gen == scanGeneration.get()) {
                        _state.update { it.copy(probingSubIds = it.probingSubIds - activeSourceIds) }
                    }
                }

                val intervalMin = _state.value.settings.autoIntervalMin
                if (!isScanActive(gen) || singleCycle || intervalMin <= 0) break

                appendLog("Next auto-scan in ${intervalMin}m", LogLevel.INFO)
                ScanForegroundService.updateNotification(
                    appCtx,
                    if (isFa()) "اسکن بعدی در ${intervalMin} دقیقه" else "Waiting ${intervalMin}m for next cycle",
                    100,
                    gen,
                )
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
                _state.update { it.copy(stage = ScanStage.ERROR, probingSubIds = it.probingSubIds - activeSourceIds) }
            }
        } finally {
            var notifySuccess: Boolean? = null
            synchronized(scanLock) {
                if (gen == scanGeneration.get()) {
                    xrayEngine.stopActive()
                    _state.update { it.copy(isRunning = false, probingSubIds = it.probingSubIds - activeSourceIds) }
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
        privateSubs: List<app.subscanner.android.core.PrivateSub> = emptyList(),
        updateSubscriptions: Boolean = true,
    ) {
        val settings = _state.value.settings
        val rawUniqueLines = LinkedHashSet<String>()
        val sourceKeysById = HashMap<String, MutableSet<String>>()
        fun recordSourceLines(sourceId: String, lines: List<String>) {
            if (lines.isEmpty()) return
            val bucket = sourceKeysById.getOrPut(sourceId) { LinkedHashSet() }
            for (raw in lines) {
                val key = SubParser.parseConfig(raw)?.dedupKey() ?: continue
                bucket.add(key)
            }
        }
        // Seed known cached config keys for every private sub so ownership tags stay accurate
        // even when a subscription URL expands into multiple raw files or partially refreshes.
        for (sub in privateSubs) {
            if (sub.cachedConfigs.isNotEmpty()) {
                recordSourceLines(sub.id, sub.cachedConfigs)
            }
        }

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
                        recordSourceLines(src.id, extracted)
                        appendLog("Loaded ${extracted.size} lines from ${src.fileName}", LogLevel.INFO)
                    } else if (src.cachedConfigs.isNotEmpty()) {
                        rawUniqueLines.addAll(src.cachedConfigs)
                        recordSourceLines(src.id, src.cachedConfigs)
                    }
                }
            }
        }
        if (!updateSubscriptions) {
            // Entry scan between subscription updates: use every sub's
            // cached configs exactly as stored; do not resolve or fetch URLs.
            for (sub in privateSubs) {
                if (sub.cachedConfigs.isNotEmpty()) {
                    rawUniqueLines.addAll(sub.cachedConfigs)
                    recordSourceLines(sub.id, sub.cachedConfigs)
                }
            }
            appendLog(
                "Scanning ${privateSubs.sumOf { it.cachedConfigs.size }} cached subscription configs without updating subscriptions.",
                LogLevel.INFO,
            )
        }
        if (!isScanActive(gen)) return

        val subOwnersByResolvedUrl = LinkedHashMap<String, MutableSet<String>>()
        val subsByUrl = privateSubs.groupBy { it.url }
        val subUrls: List<String> = if (rawLinks.isNotEmpty()) {
            val resolved = LinkedHashSet<String>()
            for (rawUrl in rawLinks) {
                if (!isScanActive(gen)) break
                val owners = subsByUrl[rawUrl]?.map { it.id }.orEmpty()
                val normalized = fetcher.normalizeSubUrls(listOf(rawUrl)) { msg, lvl -> appendLog(msg, lvl) }
                for (u in normalized) {
                    resolved.add(u)
                    if (owners.isNotEmpty()) {
                        subOwnersByResolvedUrl.getOrPut(u) { LinkedHashSet() }.addAll(owners)
                    }
                }
            }
            resolved.toList()
        } else {
            emptyList()
        }
        if (!isScanActive(gen)) return

        if (subUrls.isEmpty() && rawUniqueLines.isEmpty()) {
            // No URL resolved (offline / normalize failed): fall back to each
            // sub's cached configs instead of scanning nothing.
            for (sub in privateSubs) {
                if (sub.cachedConfigs.isNotEmpty()) {
                    rawUniqueLines.addAll(sub.cachedConfigs)
                    recordSourceLines(sub.id, sub.cachedConfigs)
                    appendLog(
                        "No reachable URL for ${sub.name} · using ${sub.cachedConfigs.size} cached configs",
                        LogLevel.WARN,
                    )
                }
            }
        }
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
            ScanForegroundService.updateNotification(
                appCtx,
                if (isFa()) "دریافت ${subUrls.size} منبع…" else "Fetching ${subUrls.size} sources…",
                5,
                gen,
            )

            val fetchSem = Semaphore(4)
            val fetchedDone = AtomicInteger(0)
            val totalUrls = subUrls.size
            val fetchedPairs: List<Pair<String, List<String>>> = coroutineScope {
                subUrls.map { url ->
                    async(Dispatchers.IO) {
                        fetchSem.withPermit {
                            if (!isScanActive(gen)) return@withPermit url to emptyList()
                            var list = fetcher.fetchConfigs(url) { msg, lvl -> appendLog(msg, lvl) }
                            if (list.isEmpty() && isScanActive(gen)) {
                                // One short-delay retry: a single empty/timeout
                                // fetch must not zero out a whole subscription.
                                delay(1_200)
                                if (isScanActive(gen)) {
                                    list = fetcher.fetchConfigs(url) { msg, lvl -> appendLog(msg, lvl) }
                                }
                            }
                            val done = fetchedDone.incrementAndGet()
                            val frac = 0.05f + (done.toFloat() / totalUrls.coerceAtLeast(1)) * 0.11f
                            _state.update { it.copy(progress = frac) }
                            appendLog("Fetched ${list.size} lines ($done/$totalUrls) · ${SubFetcher.redactUrlForLog(url)}", LogLevel.INFO)
                            ScanForegroundService.updateNotification(
                                appCtx,
                                if (isFa()) "دریافت $done/$totalUrls منبع…" else "Fetching $done/$totalUrls sources…",
                                (frac * 100).toInt(),
                                gen,
                            )
                            url to list
                        }
                    }
                }.awaitAll()
            }
            if (!isScanActive(gen)) return
            fetchedPairs.forEach { (url, list) ->
                rawUniqueLines.addAll(list)
                subOwnersByResolvedUrl[url]?.forEach { ownerId ->
                    recordSourceLines(ownerId, list)
                }
            }
            // Owners whose every URL still returned nothing fall back to their
            // cached configs (ownership already seeded above), so they are
            // scanned now instead of waiting for a manual Scan All.
            val fetchedByOwner = HashMap<String, Int>()
            fetchedPairs.forEach { (url, list) ->
                subOwnersByResolvedUrl[url]?.forEach { ownerId ->
                    fetchedByOwner[ownerId] = (fetchedByOwner[ownerId] ?: 0) + list.size
                }
            }
            val fallbackOwners = ScanFetchFallback.ownersNeedingFallback(
                ownerIds = privateSubs.map { it.id },
                fetchedCountByOwner = fetchedByOwner,
                cachedCountByOwner = privateSubs.associate { it.id to it.cachedConfigs.size },
            )
            for (sub in privateSubs) {
                if (sub.id in fallbackOwners) {
                    rawUniqueLines.addAll(sub.cachedConfigs)
                    recordSourceLines(sub.id, sub.cachedConfigs)
                    appendLog(
                        "Fetch returned no configs for ${sub.name} · using ${sub.cachedConfigs.size} cached configs",
                        LogLevel.WARN,
                    )
                }
            }
        }

        val activeSourceIds = (privateSubs.map { it.id } + localFiles.map { it.id }).toSet()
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
        appendLog("Parsed ${uniqueTargets.size} unique configs · Stage 1: TCP ordering hint (no filtering)", LogLevel.OK)

        if (uniqueTargets.isEmpty()) {
            if (preserveExistingResults) appendLog("No new configs parsed · previous results kept.", LogLevel.WARN)
            _state.update { it.copy(stage = ScanStage.DONE, progress = 1f) }
            return
        }

        val scanStartMs = System.currentTimeMillis()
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
                        if (!isScanActive(gen)) return@withPermit node.copy(tcpPingMs = Int.MAX_VALUE)
                        val hostKey = node.details.host.trim().trim('[', ']')
                        val ip = dnsCache[hostKey] ?: resolveHostIpv4(hostKey, dnsCache)
                        // TCP/DNS is an ordering hint only. DNS failure,
                        // TCP timeout/refusal and UDP-native nodes all
                        // continue to the same real engine probe manual
                        // per-sub ping uses; nothing is dropped here.
                        val ping = when {
                            ip.isEmpty() -> null
                            EngineSupport.isUdpNative(node.details) -> Int.MAX_VALUE
                            else -> tcpConnectPingMs(ip, node.details.port, timeoutMs = TCP_TIMEOUT_MS)
                        }
                        if (ping != null) reachableCount.incrementAndGet()
                        val result = node.copy(ip = ip, tcpPingMs = ping ?: Int.MAX_VALUE)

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
                                if (isFa()) "تست TCP: $c/$total · $reach پاسخگو" else "TCP check $c/$total · $reach reachable",
                                (frac * 100).toInt(),
                                gen,
                            )
                        }
                        result
                    }
                }
            }.awaitAll().let { all -> ScanCandidateOrdering.orderByTcpHint(all) }
        }

        val tcpSec = (System.currentTimeMillis() - scanStartMs) / 1000L
        appendLog(
            "TCP ordering hint done in ${tcpSec}s: ${reachableCount.get()}/$total responded; " +
                "all ${candidates.size} candidates continue to engine verify · Stage 2: Xray verify",
            LogLevel.OK,
        )
        if (candidates.isEmpty() || !isScanActive(gen)) {
            _state.update { it.copy(stage = if (!isScanActive(gen)) ScanStage.STOPPED else ScanStage.DONE, progress = 1f) }
            return
        }

        _state.update { it.copy(stage = ScanStage.XRAY, progress = 0.50f, tcpReachable = reachableCount.get()) }
        val verifiedAll = ArrayList<VerifiedNode>()
        val verifiedLock = Any()
        val lastUiPushMs = java.util.concurrent.atomic.AtomicLong(0L)
        val liveDoneCount = AtomicInteger(0)
        // Ping accuracy alignment (1.5.0): per-sub ping felt more
        // accurate than Scan All because it probes with a >=6s
        // timeout in batches of batchTestConcurrency (default 32),
        // while Scan All used the raw settings timeout (default 3s)
        // in batches of up to 100 concurrent engine probes — heavy
        // contention inflates measured delay and slow-but-alive nodes
        // time out. Scan All now uses the same timeout floor and the
        // same batch concurrency as the per-sub path.
        val probeTimeoutSec = maxOf(settings.timeoutSec, 6)
        val batchSize = settings.batchTestConcurrency.coerceIn(1, 32)
        val batches = candidates.chunked(batchSize)
        var doneCandidates = 0
        val errorBudget = AtomicInteger(8)

        for (batch in batches) {
            if (!isScanActive(gen)) return
            val okNodes = testBatchRouted(
                candidates = batch,
                timeoutSec = probeTimeoutSec,
                isCancelled = { !isScanActive(gen) },
                onDiagnostic = { msg, lvl -> appendLog(msg, lvl) },
                errorBudget = errorBudget,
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
                                Pair(
                                    ResultsExporter.groupByExitIp(verifiedAll),
                                    mapVerifiedNodesToSources(verifiedAll, sourceKeysById),
                                )
                            } else {
                                null
                            }
                        }
                    }
                    if (snapshotGroups != null) {
                        val (groups, sourceResults) = snapshotGroups
                        val ts = ResultsExporter.nowTimestamp()
                        _state.update { st ->
                            val mergedSources = LinkedHashMap(st.privateSubNodeResults)
                            for (sid in activeSourceIds) {
                                val found = sourceResults[sid]
                                if (!found.isNullOrEmpty()) mergedSources[sid] = found
                            }
                            st.copy(
                                countries = groups,
                                privateSubNodeResults = mergedSources,
                                lastUpdatedAt = ts,
                            )
                        }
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
            val batchPair = synchronized(verifiedLock) {
                if (okNodes.isNotEmpty() || verifiedAll.isNotEmpty()) {
                    Pair(
                        ResultsExporter.groupByExitIp(verifiedAll),
                        mapVerifiedNodesToSources(verifiedAll, sourceKeysById),
                    )
                } else {
                    Pair(emptyList(), emptyMap())
                }
            }
            val groupsSnapshot = batchPair.first
            val sourceSnapshot = batchPair.second
            if (!preserveExistingResults && groupsSnapshot.isNotEmpty()) {
                val ts = ResultsExporter.nowTimestamp()
                _state.update { st ->
                    val mergedSources = LinkedHashMap(st.privateSubNodeResults)
                    for (sid in activeSourceIds) {
                        val found = sourceSnapshot[sid]
                        if (!found.isNullOrEmpty()) mergedSources[sid] = found
                    }
                    st.copy(
                        countries = groupsSnapshot,
                        privateSubNodeResults = mergedSources,
                        lastUpdatedAt = ts,
                    )
                }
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
                if (isFa()) "تست Xray: $doneCandidates/${candidates.size} · $uniq سالم" else "Xray $doneCandidates/${candidates.size} · $uniq working",
                (frac * 100).toInt(),
                gen,
            )
        }

        val elapsedSec = (System.currentTimeMillis() - scanStartMs) / 1000L
        val finalPair = synchronized(verifiedLock) {
            if (verifiedAll.isNotEmpty()) {
                Pair(
                    ResultsExporter.groupByExitIp(verifiedAll),
                    mapVerifiedNodesToSources(verifiedAll, sourceKeysById),
                )
            } else {
                Pair(emptyList(), emptyMap())
            }
        }
        val finalGroups = finalPair.first
        val finalSources = finalPair.second
        if (finalGroups.isNotEmpty()) {
            val ts = ResultsExporter.nowTimestamp()
            _state.update { st ->
                val mergedSources = LinkedHashMap(st.privateSubNodeResults)
                for (sid in activeSourceIds) {
                    val found = finalSources[sid]
                    if (found != null) {
                        mergedSources[sid] = found
                    } else if (!preserveExistingResults) {
                        mergedSources[sid] = emptyMap()
                    }
                }
                st.copy(
                    countries = finalGroups,
                    privateSubNodeResults = mergedSources,
                    probingSubIds = st.probingSubIds - activeSourceIds,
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
            _state.update { st ->
                val mergedSources = if (preserveExistingResults) {
                    st.privateSubNodeResults
                } else {
                    val m = LinkedHashMap(st.privateSubNodeResults)
                    for (sid in activeSourceIds) m[sid] = emptyMap()
                    m
                }
                st.copy(
                    privateSubNodeResults = mergedSources,
                    probingSubIds = st.probingSubIds - activeSourceIds,
                    stage = ScanStage.DONE,
                    progress = 1f,
                )
            }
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

/** Pure Scan All candidate ordering: TCP hint sorts, never filters. */
object ScanCandidateOrdering {
    fun orderByTcpHint(candidates: List<ParsedNode>): List<ParsedNode> {
        val known = candidates.filter { it.tcpPingMs != Int.MAX_VALUE }
            .sortedBy { it.tcpPingMs }
        val unknown = candidates.filter { it.tcpPingMs == Int.MAX_VALUE }
        if (unknown.isEmpty() || known.isEmpty()) return known + unknown
        val merged = ArrayList<ParsedNode>(candidates.size)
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
        return merged
    }
}

/** Pure entry scan / subscription-update policy (unit-tested). */
object AutoScanPolicy {
    /** Absorbs duplicate entry callbacks and trivial rapid re-entries. */
    const val ENTRY_DEBOUNCE_MS: Long = 60L * 1000L

    /**
     * Scanning is unconditional on app entry: every genuine entry scans
     * existing configs unless a scan is already running or an
     * entry-triggered scan started less than [ENTRY_DEBOUNCE_MS] ago
     * in this process (rotation / duplicate callbacks).
     */
    fun shouldScanOnEntry(
        nowMs: Long,
        lastEntryScanStartedAtMs: Long,
        isRunning: Boolean,
    ): Boolean {
        if (isRunning) return false
        if (lastEntryScanStartedAtMs <= 0L) return true
        return nowMs - lastEntryScanStartedAtMs >= ENTRY_DEBOUNCE_MS
    }

    /**
     * Only subscription refresh is interval-gated. [lastAutoUpdateAtMs]
     * is persisted (0 = never updated); EVERY_ENTRY refreshes on each
     * entry scan. A due update is always followed by that entry scan.
     */
    fun shouldUpdateSubscriptions(
        nowMs: Long,
        interval: app.subscanner.android.core.SubAutoUpdateInterval,
        lastAutoUpdateAtMs: Long,
    ): Boolean {
        if (interval == app.subscanner.android.core.SubAutoUpdateInterval.EVERY_ENTRY) return true
        if (lastAutoUpdateAtMs <= 0L) return true
        return nowMs - lastAutoUpdateAtMs >= interval.intervalMs
    }
}

/** Pure cached-config fallback selection (unit-tested). */
object ScanFetchFallback {
    /**
     * Owners that fetched zero configs across all their URLs but have
     * cached configs to scan instead.
     */
    fun ownersNeedingFallback(
        ownerIds: List<String>,
        fetchedCountByOwner: Map<String, Int>,
        cachedCountByOwner: Map<String, Int>,
    ): Set<String> = ownerIds.filterTo(LinkedHashSet()) { id ->
        (fetchedCountByOwner[id] ?: 0) <= 0 && (cachedCountByOwner[id] ?: 0) > 0
    }
}
