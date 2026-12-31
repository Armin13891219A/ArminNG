package app.subscanner.android.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import app.subscanner.android.core.LogLevel
import app.subscanner.android.core.VpnEngine
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.core.VpnUiState
import app.subscanner.android.scan.ScanManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.security.SecureRandom

object VpnManager {

    private val _state = MutableStateFlow(VpnUiState())
    val state: StateFlow<VpnUiState> = _state.asStateFlow()

    @Volatile
    internal var pendingNode: VerifiedNode? = null

    @Volatile
    private var appContext: Context? = null

    internal fun rememberContext(context: Context) {
        appContext = context.applicationContext
    }

    private fun refreshWidget() {
        appContext?.let { app.subscanner.android.widget.ArminWidget.refresh(it) }
    }

    internal data class SpeedTestEndpoint(
        val port: Int,
        val username: String,
        val password: String,
    )

    internal val speedTestEndpoint: SpeedTestEndpoint by lazy {
        val random = SecureRandom()
        fun token(bytes: Int): String {
            val raw = ByteArray(bytes)
            random.nextBytes(raw)
            return raw.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }
        SpeedTestEndpoint(
            port = 24_000 + random.nextInt(20_000),
            username = "arminng-" + token(8),
            password = token(24),
        )
    }

    fun prepareVpnIntent(context: Context): Intent? = VpnService.prepare(context)

    fun startVpn(context: Context, node: VerifiedNode) {
        rememberContext(context)
        pendingNode = node
        _state.value = VpnUiState(
            status = VpnStatus.CONNECTING,
            activeNode = node,
            pingMs = node.pingMs,
        )
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_START
        }
        val started = runCatching {
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }
        started.onFailure { e ->
            pendingNode = null
            val msg = (e.message ?: e.javaClass.simpleName).take(160)
            logVpn("VPN start failed: $msg", LogLevel.ERR)
            resetDisconnected("Could not start the VPN service — open the app and try again")
        }
        refreshWidget()
    }

    fun startFirefoxVpn(context: Context) {
        val node = firefoxPlaceholderNode()
        startVpn(context, node)
    }

    fun firefoxPlaceholderNode(): VerifiedNode {
        val fx = app.subscanner.android.firefox.FirefoxCoreManager.state.value
        val code = when {
            fx.selection.length == 2 -> fx.selection.uppercase()
            fx.exitCountryCode.length == 2 -> fx.exitCountryCode.uppercase()
            else -> "FX"
        }
        val name = when {
            fx.selection == "fastest" -> "Firefox · Fastest"
            fx.selectionName.isNotBlank() -> fx.selectionName
            else -> "Firefox VPN"
        }
        val details = app.subscanner.android.core.NodeDetails(
            protocol = "firefox",
            host = app.subscanner.android.firefox.FirefoxCoreManager.PROXY_HOST,
            port = app.subscanner.android.firefox.FirefoxCoreManager.PROXY_PORT,
            net = "masque",
            security = "tls",
        )
        return VerifiedNode(
            rawConfig = "firefox://mozilla-fastly#Firefox-VPN",
            details = details,
            pingMs = 0,
            exitIp = fx.exitIp,
            country = name,
            countryCode = code,
        )
    }

    fun switchNode(context: Context, node: VerifiedNode) {
        rememberContext(context)
        val previous = _state.value
        if (previous.status == VpnStatus.DISCONNECTED || previous.status == VpnStatus.ERROR) {
            startVpn(context, node)
            return
        }
        pendingNode = node
        updateState {
            it.copy(
                status = VpnStatus.CONNECTING,
                activeNode = node,
                pingMs = node.pingMs,
                errorMessage = "",
            )
        }
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_SWITCH
        }
        runCatching { context.applicationContext.startService(intent) }
            .onFailure { e ->
                pendingNode = null
                _state.value = previous
                val msg = (e.message ?: e.javaClass.simpleName).take(160)
                logVpn("VPN switch failed to start: $msg", LogLevel.ERR)
            }
        refreshWidget()
    }

    /**
     * Engine toggle entry point. Disconnected: selection only. Connected
     * (or connecting) on the other engine: live switch through the same
     * ACTION_SWITCH path as a node switch — the service stops the old
     * engine, starts the new one and probes before reporting Connected.
     * Returns false when a live switch to Xray has no candidate node, so
     * the caller can say so instead of silently keeping the old engine.
     */
    fun switchEngine(context: Context, engine: VpnEngine): Boolean {
        rememberContext(context)
        val snap = _state.value
        val activeEngine = snap.activeEngine
            ?: if (snap.activeNode?.details?.protocol == "firefox") VpnEngine.FIREFOX else VpnEngine.XRAY
        val plan = EngineSwitchPolicy.decideForEngine(snap.status, activeEngine, engine)
        if (plan == EngineSwitchPlan.SETTING_ONLY) {
            ScanManager.updateSettings { it.copy(vpnEngine = engine) }
            return true
        }
        val node = if (engine == VpnEngine.FIREFOX) {
            firefoxPlaceholderNode()
        } else {
            // Prefer keeping the current node when the target engine can
            // run it; otherwise fall back to the best compatible candidate.
            val current = snap.activeNode
            if (current != null &&
                app.subscanner.android.core.EngineSupport.supports(engine, current.details)
            ) {
                current
            } else {
                pickBestCandidate(engine = engine)
            }
        }
        if (node == null) {
            logVpn("Engine switch to ${engine.name} skipped: no verified or pinned node available", LogLevel.WARN)
            return false
        }
        ScanManager.updateSettings { it.copy(vpnEngine = engine) }
        logVpn("Switching engine to ${engine.name}…", LogLevel.INFO)
        switchNode(context, node)
        return true
    }

    fun stopVpn(context: Context) {
        rememberContext(context)
        pendingNode = null
        val previous = _state.value
        resetDisconnected()
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_STOP
        }
        runCatching { context.applicationContext.startService(intent) }
            .onFailure { e ->
                _state.value = previous
                val msg = (e.message ?: e.javaClass.simpleName).take(160)
                logVpn("VPN stop failed to reach the service: $msg", LogLevel.WARN)
            }
        refreshWidget()
    }

    fun retestPing(context: Context) {
        if (_state.value.status != VpnStatus.CONNECTED) return
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_PING
        }
        runCatching { context.applicationContext.startService(intent) }
    }

    fun runSpeedTest(context: Context) {
        rememberContext(context)
        if (_state.value.status != VpnStatus.CONNECTED) return
        if (_state.value.speedPhase == app.subscanner.android.core.SpeedTestPhase.DOWNLOADING ||
            _state.value.speedPhase == app.subscanner.android.core.SpeedTestPhase.UPLOADING
        ) {
            return
        }
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_SPEED_TEST
        }
        runCatching { context.applicationContext.startService(intent) }
    }

    fun cancelSpeedTest(context: Context) {
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_SPEED_CANCEL
        }
        runCatching { context.applicationContext.startService(intent) }
    }

    fun nextNode(context: Context) {
        // CONNECTING included: Next abandons the in-flight attempt. The
        // service picks a candidate before cancelling anything, so a
        // no-candidate tap leaves the current attempt untouched.
        if (!NextNodePolicy.canNext(_state.value.status)) return
        // Firefox has no next node (UI hides the button); never let a
        // stray call switch the engine behind the user's back.
        if (_state.value.activeNode?.details?.protocol == "firefox" ||
            pendingNode?.details?.protocol == "firefox"
        ) return
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_NEXT
        }
        runCatching { context.applicationContext.startService(intent) }
    }

    fun reloadVpn(context: Context) {
        if (_state.value.status != VpnStatus.CONNECTED) return
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_RELOAD
        }
        runCatching { context.applicationContext.startService(intent) }
    }

    fun pickBestCandidate(
        excludeKeys: Set<String> = emptySet(),
        engine: VpnEngine = ScanManager.state.value.settings.vpnEngine,
    ): VerifiedNode? {
        val snap = ScanManager.state.value
        // Candidates must be runnable by the engine that will connect:
        // under XRAY a mihomo-only node is not a candidate, under MIHOMO
        // every node protocol is. Firefox has no node candidates.
        val nodeEngine = if (engine == VpnEngine.FIREFOX) VpnEngine.XRAY else engine
        val scanned = snap.mergedCountries().flatMap { it.items }
            .filter { app.subscanner.android.core.EngineSupport.supports(nodeEngine, it.details) }
        val pinned = snap.pinnedNodes
            .filter { it.lastPingMs > 0 }
            .mapNotNull { it.toVerifiedNode() }
            .filter { app.subscanner.android.core.EngineSupport.supports(nodeEngine, it.details) }
        return app.subscanner.android.core.AutoBest.chooseFastest(
            scanned = scanned,
            pinned = pinned,
            excludeKeys = excludeKeys,
        )
    }

    internal fun updateState(transform: (VpnUiState) -> VpnUiState) {
        _state.update(transform)
        refreshWidget()
    }

    internal fun resetDisconnected(error: String = "") {
        _state.value = if (error.isBlank()) {
            VpnUiState(status = VpnStatus.DISCONNECTED)
        } else {
            VpnUiState(status = VpnStatus.ERROR, errorMessage = error)
        }
        refreshWidget()
    }

    internal fun logVpn(msg: String, level: LogLevel = LogLevel.INFO) {
        ScanManager.logExternal(msg, level)
    }
}