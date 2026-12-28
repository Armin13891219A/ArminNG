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
        ContextCompat.startForegroundService(context.applicationContext, intent)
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

    /** Placeholder node for a free engine, same shape as the Firefox one. */
    fun freeEnginePlaceholderNode(mode: app.subscanner.android.core.FreeEngineMode): VerifiedNode {
        val (name, code) = when (mode) {
            app.subscanner.android.core.FreeEngineMode.WARP -> "Cloudflare WARP" to "WA"
            app.subscanner.android.core.FreeEngineMode.PSIPHON -> "Psiphon" to "PS"
            app.subscanner.android.core.FreeEngineMode.TOR -> "Tor" to "TO"
        }
        return VerifiedNode(
            rawConfig = "${mode.protocol}://free#${name.replace(' ', '-')}",
            details = app.subscanner.android.core.NodeDetails(
                protocol = mode.protocol,
                host = app.subscanner.android.core.FreeEngines.SOCKS_HOST,
                port = mode.socksPort,
                net = "socks",
                security = "tls",
            ),
            pingMs = 0,
            exitIp = "",
            country = name,
            countryCode = code,
        )
    }

    fun switchNode(context: Context, node: VerifiedNode) {
        if (_state.value.status == VpnStatus.DISCONNECTED || _state.value.status == VpnStatus.ERROR) {
            startVpn(context, node)
            return
        }
        pendingNode = node
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_SWITCH
        }
        context.applicationContext.startService(intent)
        refreshWidget()
    }

    fun stopVpn(context: Context) {
        rememberContext(context)
        pendingNode = null
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_STOP
        }
        context.applicationContext.startService(intent)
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
