package app.subscanner.android.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import app.subscanner.android.core.LogLevel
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

    /**
     * Loopback endpoint for the internal through-tunnel speed test.
     * Port and credentials are random per process, memory-only, never
     * logged or persisted (Soozani design, adopted in review).
     */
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
        // startForegroundService throws when the app is backgrounded
        // without an exemption (tile/widget races, Android 12+ FGS
        // limits). Without the guard the UI stayed CONNECTING forever
        // for a service that never started; roll back to an honest ERROR.
        val started = runCatching {
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }
        started.onFailure { e ->
            pendingNode = null
            val msg = (e.message ?: e.javaClass.simpleName).take(160)
            logVpn("VPN start failed: $msg", LogLevel.ERR)
            resetDisconnected("Could not start the VPN service — open the app and try again")
        }
        // Widget must show «در حال اتصال…» immediately (1.2.0 bug: the
        // CONNECTING transition never refreshed the widget).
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
        // Reflect the switch synchronously: until the service body runs,
        // the UI/widget otherwise still claimed CONNECTED on the old
        // config (and the auto-best watcher could read that stale
        // CONNECTED as success for the new node).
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
                // The old tunnel is still up in the service; restore its
                // state instead of leaving a phantom CONNECTING.
                pendingNode = null
                _state.value = previous
                val msg = (e.message ?: e.javaClass.simpleName).take(160)
                logVpn("VPN switch failed to start: $msg", LogLevel.ERR)
            }
        refreshWidget()
    }

    fun stopVpn(context: Context) {
        rememberContext(context)
        pendingNode = null
        // Disconnect is reflected synchronously, before the service body
        // runs: a connect still in flight must not keep the UI (or the
        // widget/tile) showing CONNECTING/CONNECTED after the user
        // already tapped disconnect. The service serializes the actual
        // teardown behind the in-flight operation and cancels it.
        val previous = _state.value
        resetDisconnected()
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_STOP
        }
        runCatching { context.applicationContext.startService(intent) }
            .onFailure { e ->
                // The stop intent never reached the service, so the
                // tunnel may still be up: restore the honest state
                // instead of claiming disconnected.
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
        context.applicationContext.startService(intent)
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
        context.applicationContext.startService(intent)
    }

    fun cancelSpeedTest(context: Context) {
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_SPEED_CANCEL
        }
        context.applicationContext.startService(intent)
    }

    fun nextNode(context: Context) {
        if (_state.value.status != VpnStatus.CONNECTED && _state.value.status != VpnStatus.RECONNECTING) return
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_NEXT
        }
        context.applicationContext.startService(intent)
    }

    fun reloadVpn(context: Context) {
        if (_state.value.status != VpnStatus.CONNECTED) return
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_RELOAD
        }
        context.applicationContext.startService(intent)
    }

    fun pickBestCandidate(excludeKeys: Set<String> = emptySet()): VerifiedNode? {
        val snap = ScanManager.state.value
        // Rank by best warm sample (latency floor), not the displayed median:
        // median ranking picked stable-but-slower exits and real speed
        // regressed. Unprobed pinned nodes (lastPingMs <= 0) are excluded so
        // an untested config can never win as a fake 1 ms "best".
        // Merged view: personal-sub / imported-txt configs compete too.
        val scanned = snap.mergedCountries().flatMap { it.items }
        val pinned = snap.pinnedNodes
            .filter { it.lastPingMs > 0 }
            .mapNotNull { it.toVerifiedNode() }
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
