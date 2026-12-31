package app.subscanner.android.vpn

import android.content.Context
import app.subscanner.android.core.AutoBestPhase
import app.subscanner.android.core.AutoBestUiState
import app.subscanner.android.core.LogLevel
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.VpnEngine
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.scan.ScanManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * One-tap "best config automatically": scan everything once, pick the
 * fastest verified config by the app's existing ranking metric, then
 * connect (or switch) to it.
 *
 * Shared by the Home screen and the home-screen widget so both behave
 * identically. VPN permission itself can only be granted from an Activity;
 * when it is missing, [start] reports WAITING_PERMISSION and invokes
 * [onPermissionNeeded] so the caller can open the app / permission flow,
 * after which [start] is called again.
 */
object AutoBestManager {

    private val _state = MutableStateFlow(AutoBestUiState())
    val state: StateFlow<AutoBestUiState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watchJob: Job? = null

    @Volatile
    private var generation = 0

    /**
     * Dedup key of the node whose connect/switch this manager initiated
     * and has not yet seen resolve. Cancelling auto-best must also cancel
     * that in-flight connect — otherwise the VPN connected anyway seconds
     * after the user cancelled.
     */
    @Volatile
    private var connectingKey: String? = null

    fun start(context: Context, onPermissionNeeded: () -> Unit = {}) {
        val appCtx = context.applicationContext
        ScanManager.init(appCtx)
        if (_state.value.isRunning && _state.value.phase != AutoBestPhase.WAITING_PERMISSION) {
            return
        }

        // Auto-best is about scanned node configs; Firefox has no nodes, so
        // make the engine explicit instead of silently connecting through
        // it. A MIHOMO selection is a node engine and is kept as-is.
        if (ScanManager.state.value.settings.vpnEngine == VpnEngine.FIREFOX) {
            ScanManager.updateSettings { it.copy(vpnEngine = VpnEngine.XRAY) }
        }

        if (VpnManager.prepareVpnIntent(appCtx) != null) {
            _state.value = AutoBestUiState(phase = AutoBestPhase.WAITING_PERMISSION)
            onPermissionNeeded()
            return
        }

        val gen = ++generation
        _state.value = AutoBestUiState(phase = AutoBestPhase.SCANNING)
        ScanManager.logExternal("Auto-best: scanning for the fastest config…", LogLevel.INFO)
        app.subscanner.android.widget.ArminWidget.refresh(appCtx)

        val started = ScanManager.startScan(
            context = appCtx,
            preserveExistingResults = true,
            singleCycle = true,
        ) { success ->
            if (gen != generation) return@startScan
            if (!success) {
                // No sources / scan stopped: a pinned verified node is
                // still a real, tested fallback; anything else is an error.
                val fallback = VpnManager.pickBestCandidate()
                if (fallback != null) {
                    connect(appCtx, fallback, gen)
                } else {
                    fail(appCtx, "No verified config found — add a subscription or pin a config")
                }
                return@startScan
            }
            val best = VpnManager.pickBestCandidate()
            if (best == null) {
                fail(appCtx, "Scan finished but no verified config was found")
            } else {
                connect(appCtx, best, gen)
            }
        }
        if (!started && gen == generation && _state.value.phase == AutoBestPhase.SCANNING) {
            // startScan already reported through the callback above.
            app.subscanner.android.widget.ArminWidget.refresh(appCtx)
        }
    }

    fun cancel(context: Context) {
        if (!_state.value.isRunning) return
        generation++
        watchJob?.cancel()
        watchJob = null
        if (ScanManager.state.value.isRunning) {
            ScanManager.stopScan()
        }
        if (connectingKey != null) {
            connectingKey = null
            VpnManager.stopVpn(context)
        }
        _state.value = AutoBestUiState(phase = AutoBestPhase.CANCELLED)
        ScanManager.logExternal("Auto-best cancelled", LogLevel.WARN)
        app.subscanner.android.widget.ArminWidget.refresh(context.applicationContext)
    }

    private fun connect(context: Context, node: VerifiedNode, gen: Int) {
        val current = VpnManager.state.value
        val active = current.status == VpnStatus.CONNECTED ||
            current.status == VpnStatus.CONNECTING ||
            current.status == VpnStatus.RECONNECTING
        _state.value = AutoBestUiState(
            phase = AutoBestPhase.CONNECTING,
            selectedCountryCode = node.countryCode,
            selectedPingMs = node.pingMs,
        )
        ScanManager.logExternal(
            "Auto-best selected ${node.countryCode} · ${node.pingMs}ms — connecting…",
            LogLevel.OK,
        )
        app.subscanner.android.widget.ArminWidget.refresh(context)

        if (active && current.activeNode?.details?.dedupKey() == node.details.dedupKey() &&
            current.status == VpnStatus.CONNECTED
        ) {
            connectingKey = null
            _state.value = _state.value.copy(phase = AutoBestPhase.DONE)
            app.subscanner.android.widget.ArminWidget.refresh(context)
            return
        }
        connectingKey = node.details.dedupKey()
        if (active) {
            VpnManager.switchNode(context, node)
        } else {
            VpnManager.startVpn(context, node)
        }
        watchConnection(context, gen, node.details.dedupKey())
    }

    private fun watchConnection(context: Context, gen: Int, expectedKey: String) {
        watchJob?.cancel()
        watchJob = scope.launch {
            val deadline = System.currentTimeMillis() + 45_000L
            while (gen == generation && System.currentTimeMillis() < deadline) {
                val snap = VpnManager.state.value
                when (
                    AutoBestWatchPolicy.decide(
                        status = snap.status,
                        activeKey = snap.activeNode?.details?.dedupKey(),
                        expectedKey = expectedKey,
                    )
                ) {
                    AutoBestWatchOutcome.DONE -> {
                        connectingKey = null
                        _state.value = _state.value.copy(phase = AutoBestPhase.DONE)
                        app.subscanner.android.widget.ArminWidget.refresh(context)
                        return@launch
                    }
                    AutoBestWatchOutcome.FAILED -> {
                        fail(
                            context,
                            snap.errorMessage.ifBlank {
                                if (snap.status == VpnStatus.CONNECTED) {
                                    "Connected to a different config than the selected one"
                                } else {
                                    "Connection failed"
                                }
                            },
                        )
                        return@launch
                    }
                    AutoBestWatchOutcome.DISCONNECTED -> {
                        fail(context, "Disconnected before the connection completed")
                        return@launch
                    }
                    AutoBestWatchOutcome.WAITING -> delay(400L)
                }
            }
            if (gen == generation && _state.value.phase == AutoBestPhase.CONNECTING) {
                fail(context, "Connection did not become ready in time")
            }
        }
    }

    private fun fail(context: Context, message: String) {
        connectingKey = null
        _state.value = AutoBestUiState(
            phase = AutoBestPhase.ERROR,
            errorMessage = message,
        )
        ScanManager.logExternal("Auto-best failed: $message", LogLevel.ERR)
        app.subscanner.android.widget.ArminWidget.refresh(context)
    }
}
