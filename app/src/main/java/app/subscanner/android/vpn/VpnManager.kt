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

object VpnManager {

    private val _state = MutableStateFlow(VpnUiState())
    val state: StateFlow<VpnUiState> = _state.asStateFlow()

    @Volatile
    internal var pendingNode: VerifiedNode? = null

    fun prepareVpnIntent(context: Context): Intent? = VpnService.prepare(context)

    fun startVpn(context: Context, node: VerifiedNode) {
        pendingNode = node
        _state.value = VpnUiState(
            status = VpnStatus.CONNECTING,
            activeNode = node,
            pingMs = node.pingMs,
        )
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_START
        }
        runCatching {
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }.onFailure { e ->
            resetDisconnected(e.message ?: "Could not start VPN service")
            logVpn("Failed to start VPN service: ${e.message ?: e.javaClass.simpleName}", LogLevel.ERR)
        }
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
        if (_state.value.status == VpnStatus.DISCONNECTED || _state.value.status == VpnStatus.ERROR) {
            startVpn(context, node)
            return
        }
        pendingNode = node
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_SWITCH
        }
        runCatching {
            context.applicationContext.startService(intent)
        }.onFailure {
            startVpn(context, node)
        }
    }

    fun stopVpn(context: Context) {
        pendingNode = null
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_STOP
        }
        runCatching {
            context.applicationContext.startService(intent)
        }.onFailure {
            // If service is already dead or background start is disallowed, clear UI state cleanly
            resetDisconnected()
        }
    }

    fun retestPing(context: Context) {
        if (_state.value.status != VpnStatus.CONNECTED) return
        val intent = Intent(context.applicationContext, SubScannerVpnService::class.java).apply {
            action = SubScannerVpnService.ACTION_PING
        }
        runCatching { context.applicationContext.startService(intent) }
    }

    fun nextNode(context: Context) {
        if (_state.value.status != VpnStatus.CONNECTED && _state.value.status != VpnStatus.RECONNECTING) return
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

    fun pickBestCandidate(excludeKeys: Set<String> = emptySet()): VerifiedNode? {
        val snap = ScanManager.state.value
        val scanned = snap.countries
            .flatMap { it.items }
            .sortedBy { it.pingMs }
        val pinned = snap.pinnedNodes
            .mapNotNull { it.toVerifiedNode() }
            .sortedBy { it.pingMs }
        val all = (scanned + pinned).distinctBy { it.details.dedupKey() }
        return all.firstOrNull { it.details.dedupKey() !in excludeKeys }
    }

    internal fun updateState(transform: (VpnUiState) -> VpnUiState) {
        _state.update(transform)
    }

    internal fun resetDisconnected(error: String = "") {
        _state.value = if (error.isBlank()) {
            VpnUiState(status = VpnStatus.DISCONNECTED)
        } else {
            VpnUiState(status = VpnStatus.ERROR, errorMessage = error)
        }
    }

    internal fun logVpn(msg: String, level: LogLevel = LogLevel.INFO) {
        ScanManager.logExternal(msg, level)
    }
}