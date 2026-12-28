package app.subscanner.android.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import app.subscanner.android.MainActivity
import app.subscanner.android.R
import app.subscanner.android.core.ConnectProbe
import app.subscanner.android.core.FailoverPolicy
import app.subscanner.android.core.SpeedTest
import app.subscanner.android.core.SpeedTestPhase
import app.subscanner.android.core.LogLevel
import app.subscanner.android.core.SubParser
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.core.XrayConfigBuilder
import app.subscanner.android.scan.ScanManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.util.Collections

import android.content.ComponentName
import android.service.quicksettings.TileService

class SubScannerVpnService : VpnService() {

    companion object {
        const val ACTION_START = "app.subscanner.android.vpn.START"
        const val ACTION_SWITCH = "app.subscanner.android.vpn.SWITCH"
        const val ACTION_NEXT = "app.subscanner.android.vpn.NEXT"
        const val ACTION_PING = "app.subscanner.android.vpn.PING"
        const val ACTION_SPEED_TEST = "app.subscanner.android.vpn.SPEED_TEST"
        const val ACTION_SPEED_CANCEL = "app.subscanner.android.vpn.SPEED_CANCEL"
        const val ACTION_RELOAD = "app.subscanner.android.vpn.RELOAD"
        const val ACTION_STOP = "app.subscanner.android.vpn.STOP"
        private const val CHANNEL_ID = "subscanner_vpn_channel"
        private const val NOTIF_ID = 2002
        private const val DELAY_PROBE_URL = "https://www.gstatic.com/generate_204"
        private const val HEALTH_CHECK_INTERVAL_SEC = 15
        private const val SPARKLINE_POINTS = 30
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var controller: CoreController? = null
    private var monitorJob: Job? = null
    private var speedTestJob: Job? = null
    private var activeNode: VerifiedNode? = null
    private val failedKeys: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val coreLock = Any()

    /**
     * Serializes start/switch/stop bodies. Previously each intent
     * launched an independent coroutine and stop ran synchronously on
     * the main thread, so a disconnect during connect raced the connect:
     * the connect could establish the TUN and claim CONNECTED after the
     * user had already disconnected (resurrected VPN), and two switches
     * could interleave core restarts on the same TUN.
     */
    private val lifecycleMutex = Mutex()
    private val submitLock = Any()
    private var lifecycleJob: Job? = null

    // Bumped synchronously on every start/switch/stop submission so a
    // stale operation can never resurrect CONNECTED, power Firefox on,
    // establish a TUN or start the core after being superseded.
    private val generation = GenerationGuard()

    /** Node whose connect/switch is in flight (not yet [activeNode]). */
    @Volatile
    private var connectingNode: VerifiedNode? = null

    /**
     * True from just before a Firefox power-on call until power-off
     * completes. Set before the call because a cancel landing mid-call
     * can still leave Firefox powered; teardown/switch-away must then
     * power it off even though no Firefox node ever became active.
     */
    @Volatile
    private var firefoxPoweredOn = false

    /** Consecutive missed health checks; reset on any successful (re)connect/switch. */
    @Volatile
    private var consecutiveHealthFails = 0

    /**
     * Queues a lifecycle operation (start/switch/stop/reload/next).
     * The new operation supersedes the previous one: its generation is
     * bumped synchronously (stale side effects are gated on it), the
     * previous job is cancelled and joined, and bodies run one at a
     * time under [lifecycleMutex] — so a disconnect during connect
     * unwinds the connect first, then tears down whatever it built.
     */
    private fun submitLifecycle(block: suspend (Int) -> Unit) {
        synchronized(submitLock) {
            val gen = generation.next()
            val prev = lifecycleJob
            lifecycleJob = scope.launch {
                try {
                    prev?.cancelAndJoin()
                    lifecycleMutex.withLock { block(gen) }
                } catch (_: CancellationException) {
                    // Superseded by a newer operation, which owns state
                    // and teardown from here.
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        runCatching { Libv2ray.initCoreEnv(applicationContext.filesDir.absolutePath, "") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                submitLifecycle { gen -> stopVpnLocked(gen) }
                return START_NOT_STICKY
            }
            ACTION_SWITCH -> {
                val next = VpnManager.pendingNode ?: return START_STICKY
                submitLifecycle { gen -> switchCoreNodeLocked(gen, next, isFailover = false) }
                return START_STICKY
            }
            ACTION_RELOAD -> {
                submitLifecycle { gen ->
                    // Resolve at body time: a reload queued behind a
                    // connect must reload the node that actually landed.
                    val cur = activeNode ?: connectingNode
                    if (cur != null) {
                        VpnManager.logVpn("Reloading tunnel with updated options…", LogLevel.INFO)
                        establishAndStartLocked(gen, cur)
                    }
                }
                return START_STICKY
            }
            ACTION_NEXT -> {
                submitLifecycle { gen ->
                    val currentKey = activeNode?.details?.dedupKey()
                    val exclude = FailoverExclusions.forFailover(failedKeys, currentKey)
                    val candidate = VpnManager.pickBestCandidate(excludeKeys = exclude)
                        ?: VpnManager.pickBestCandidate(
                            excludeKeys = FailoverExclusions.forFailover(emptySet(), currentKey),
                        )
                    if (candidate != null) {
                        if (!currentKey.isNullOrBlank()) failedKeys.add(currentKey)
                        switchCoreNodeLocked(gen, candidate, isFailover = false)
                    } else {
                        VpnManager.logVpn("No alternate node available to switch", LogLevel.WARN)
                    }
                }
                return START_STICKY
            }
            ACTION_PING -> {
                scope.launch { runManualPing() }
                return START_STICKY
            }
            ACTION_SPEED_TEST -> {
                runSpeedTest()
                return START_STICKY
            }
            ACTION_SPEED_CANCEL -> {
                speedTestJob?.cancel()
                speedTestJob = null
                VpnManager.updateState {
                    it.copy(speedPhase = SpeedTestPhase.IDLE, speedTestBytes = 0L)
                }
                return START_STICKY
            }
            else -> {
                val engine = ScanManager.state.value.settings.vpnEngine
                val node = VpnManager.pendingNode ?: if (engine == app.subscanner.android.core.VpnEngine.FIREFOX) {
                    VpnManager.firefoxPlaceholderNode()
                } else {
                    VpnManager.pickBestCandidate()
                }
                if (node == null) {
                    VpnManager.resetDisconnected("No verified or pinned node available")
                    requestTileRefresh()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat(buildNotification(node, 0, 0L, 0L, connecting = true))
                submitLifecycle { gen -> establishAndStartLocked(gen, node) }
                return START_STICKY
            }
        }
    }

    private fun runManualPing() {
        val ctrl = synchronized(coreLock) { controller } ?: return
        VpnManager.updateState { it.copy(isTestingPing = true) }
        val delayMs = runCatching { ctrl.measureDelay(DELAY_PROBE_URL) }.getOrDefault(-1L)
        if (delayMs > 0L) {
            VpnManager.updateState { it.copy(pingMs = delayMs.toInt(), isTestingPing = false) }
            VpnManager.logVpn("Live tunnel ping: ${delayMs}ms", LogLevel.OK)
        } else {
            VpnManager.updateState { it.copy(pingMs = 0, isTestingPing = false) }
            VpnManager.logVpn("Live tunnel ping failed/timeout", LogLevel.WARN)
        }
        requestTileRefresh()
    }

    private fun runSpeedTest() {
        if (VpnManager.state.value.status != VpnStatus.CONNECTED) return
        if (speedTestJob?.isActive == true) return
        val gen = generation.current
        val endpoint = VpnManager.speedTestEndpoint
        speedTestJob = scope.launch {
            VpnManager.updateState {
                it.copy(
                    speedPhase = SpeedTestPhase.DOWNLOADING,
                    speedTestBytes = 0L,
                    speedError = "",
                )
            }
            try {
                val result = SpeedTest.run(
                    socksPort = endpoint.port,
                    username = endpoint.username,
                    password = endpoint.password,
                    onPhase = { phase ->
                        if (generation.isCurrent(gen)) {
                            VpnManager.updateState { it.copy(speedPhase = phase) }
                        }
                    },
                    onProgressBytes = { chunk ->
                        if (generation.isCurrent(gen)) {
                            VpnManager.updateState {
                                it.copy(speedTestBytes = it.speedTestBytes + chunk)
                            }
                        }
                    },
                )
                if (!generation.isCurrent(gen)) return@launch
                VpnManager.updateState {
                    it.copy(
                        speedPhase = SpeedTestPhase.DONE,
                        downloadMbps = result.downloadMbps,
                        uploadMbps = result.uploadMbps,
                        speedTestBytes = result.downloadBytes + result.uploadBytes,
                        speedTestedAtMs = result.testedAtMs,
                        speedError = "",
                    )
                }
                VpnManager.logVpn(
                    "Speed test through tunnel: down ${SpeedTest.formatMbps(result.downloadMbps)} Mbps, " +
                        "up ${SpeedTest.formatMbps(result.uploadMbps)} Mbps",
                    LogLevel.OK,
                )
            } catch (e: CancellationException) {
                if (generation.isCurrent(gen)) {
                    VpnManager.updateState { it.copy(speedPhase = SpeedTestPhase.IDLE) }
                }
                throw e
            } catch (e: Exception) {
                if (!generation.isCurrent(gen)) return@launch
                val msg = (e.message ?: e.javaClass.simpleName).take(160)
                VpnManager.updateState {
                    it.copy(
                        speedPhase = SpeedTestPhase.ERROR,
                        speedError = msg,
                    )
                }
                VpnManager.logVpn("Speed test failed: $msg", LogLevel.WARN)
            } finally {
                app.subscanner.android.widget.ArminWidget.refresh(this@SubScannerVpnService)
            }
        }
    }

    /**
     * Full (re)connect body. Runs only under [lifecycleMutex] via
     * [submitLifecycle]; [gen] gates every side effect so a superseded
     * connect (disconnect/switch landed while a blocking call was in
     * flight) cannot power Firefox on, establish a TUN, start the core
     * or claim CONNECTED.
     */
    private suspend fun establishAndStartLocked(gen: Int, node: VerifiedNode) {
        if (!generation.isCurrent(gen)) return
        speedTestJob?.cancel()
        speedTestJob = null
        connectingNode = node
        try {
            failedKeys.clear()
            VpnManager.updateState {
                it.copy(
                    status = VpnStatus.CONNECTING,
                    activeNode = node,
                    pingMs = node.pingMs,
                    errorMessage = "",
                )
            }
            requestTileRefresh()

            val settings = ScanManager.state.value.settings
            val safeMtu = settings.vpnMtu.coerceIn(1280, 1500)
            var bridgeConfigJson: String? = null
            var effectiveNode = node

            if (node.details.protocol == "firefox") {
                VpnManager.logVpn("Starting Firefox VPN engine…", LogLevel.INFO)
                val ready = app.subscanner.android.firefox.FirefoxCoreManager.ensureRunning(this)
                if (!generation.isCurrent(gen)) return
                if (!ready) {
                    val err = app.subscanner.android.firefox.FirefoxCoreManager.state.value.coreError.ifBlank { "Firefox engine unavailable" }
                    stopVpnLocked(gen, err)
                    return
                }
                val fxState = app.subscanner.android.firefox.FirefoxCoreManager.state.value
                if (!fxState.hasAccount) {
                    stopVpnLocked(gen, "Sign in to a Firefox Account first")
                    return
                }
                if (!generation.isCurrent(gen)) return
                // Flag before the call: a cancel mid-call can still
                // leave Firefox powered, and teardown must know.
                firefoxPoweredOn = true
                val powerResult = app.subscanner.android.firefox.FirefoxCoreManager.setPower(true)
                if (powerResult.isFailure) {
                    stopVpnLocked(
                        gen,
                        powerResult.exceptionOrNull()?.message ?: "Firefox VPN power-on failed",
                    )
                    return
                }
                if (!generation.isCurrent(gen)) return
                val socksEndpoint = app.subscanner.android.firefox.FirefoxCoreManager.waitForProxyAddress(22_000L)
                if (!generation.isCurrent(gen)) return
                if (socksEndpoint == null) {
                    val msg = app.subscanner.android.firefox.FirefoxCoreManager.state.value.phaseMessage
                        .ifBlank { "Firefox VPN proxy timeout" }
                    stopVpnLocked(gen, msg)
                    return
                }
                effectiveNode = VpnManager.firefoxPlaceholderNode()
                bridgeConfigJson = XrayConfigBuilder.buildSocksBridgeVpnConfig(
                    socksHost = socksEndpoint.first,
                    socksPort = socksEndpoint.second,
                    mtu = safeMtu,
                    routingMode = settings.routingMode,
                    dnsPreset = settings.dnsPreset,
                    customDohUrl = settings.customDohUrl,
                    bypassDomains = settings.bypassDomains,
                    blockQuic = settings.blockQuic,
                    enableLocalProxy = settings.enableLocalProxy,
                    speedTestPort = VpnManager.speedTestEndpoint.port,
                    speedTestUser = VpnManager.speedTestEndpoint.username,
                    speedTestPass = VpnManager.speedTestEndpoint.password,
                )
            } else if (firefoxPoweredOn) {
                // Switching away from Firefox: power it off instead of
                // leaving it running behind the new Xray tunnel.
                powerOffFirefoxIfNeeded()
                if (!generation.isCurrent(gen)) return
            }

            // Build Android TUN interface with configurable MTU, DNS, and Bypass/Allow-Only Split Tunneling
            val builder = Builder()
                .setSession("ArminNg VPN")
                .setMtu(safeMtu)
                .addAddress("10.0.85.1", 30)
                .addRoute("0.0.0.0", 0)
                // 1.2.7: capture IPv6 too — uncaptured IPv6 let apps
                // (Instagram/Meta prefer it) stall on dead/filtered v6
                // paths outside the VPN, and leaked. DNS stays UseIPv4;
                // sniffed domains still dial by name through the proxy.
                .addAddress("fd00:85::1", 128)
                .addRoute("::", 0)
                .addDnsServer(settings.dnsPreset.ip)
                .addDnsServer(if (settings.dnsPreset.ip == "1.1.1.1") "8.8.8.8" else "1.1.1.1")

            if (settings.splitTunnelMode == app.subscanner.android.core.SplitTunnelMode.ALLOW_ONLY) {
                var added = 0
                for (pkg in settings.splitTunnelPackages) {
                    if (pkg.isNotBlank() && pkg != packageName) {
                        runCatching { builder.addAllowedApplication(pkg) }
                            .onSuccess { added++ }
                    }
                }
                if (SplitTunnelPolicy.shouldAbortAllowOnly(added)) {
                    // Zero allowed apps would route EVERY app through
                    // the VPN — the opposite of allow-only. Abort
                    // honestly instead of silently widening the tunnel.
                    stopVpnLocked(
                        gen,
                        "Split tunnel (allow only): none of the selected apps could be allowed — pick at least one installed app",
                    )
                    return
                }
            } else {
                // Critical: never route Sub Scanner's own outbound proxy sockets (or libarmancore.so) back through TUN!
                runCatching { builder.addDisallowedApplication(packageName) }
                for (pkg in settings.splitTunnelPackages) {
                    if (pkg.isNotBlank() && pkg != packageName) {
                        runCatching { builder.addDisallowedApplication(pkg) }
                    }
                }
            }

            if (!generation.isCurrent(gen)) return
            val oldFd = vpnInterface
            val pfd = builder.establish() ?: run {
                stopVpnLocked(gen, "VPN permission revoked or TUN unavailable")
                return
            }
            vpnInterface = pfd
            runCatching { oldFd?.close() }

            if (!generation.isCurrent(gen)) return
            if (!startXrayOnCurrentTun(effectiveNode, bridgeConfigJson)) {
                // startXrayOnCurrentTun already set the honest ERROR.
                stopVpnLocked(gen, error = "")
                return
            }

            // Honest state: startLoop returning only means the core process
            // is up; traffic flows seconds later. Stay CONNECTING until the
            // first real probe through the tunnel succeeds.
            updateNotification(effectiveNode, 0, 0L, 0L, connecting = true)
            val readyMs = awaitTunnelReady(gen)
            if (!generation.isCurrent(gen)) return
            if (readyMs == null) {
                VpnManager.logVpn("Tunnel did not become ready in time", LogLevel.ERR)
                stopVpnLocked(gen, "Tunnel did not become ready — try again or pick another config")
                return
            }

            activeNode = effectiveNode
            connectingNode = null
            consecutiveHealthFails = 0
            val now = System.currentTimeMillis()
            VpnManager.updateState {
                it.copy(
                    status = VpnStatus.CONNECTED,
                    activeNode = effectiveNode,
                    pingMs = readyMs.toInt(),
                    isTestingPing = false,
                    rxBytes = 0L,
                    txBytes = 0L,
                    rxBytesPerSec = 0L,
                    txBytesPerSec = 0L,
                    rxHistory = List(SPARKLINE_POINTS) { 0L },
                    txHistory = List(SPARKLINE_POINTS) { 0L },
                    connectedSinceMs = now,
                    failoverCount = 0,
                    errorMessage = "",
                )
            }
            requestTileRefresh()
            val flags = buildList {
                if (effectiveNode.details.protocol == "firefox") add("FIREFOX")
                add(settings.routingMode.name)
                add(settings.dnsPreset.label)
                add("MTU:$safeMtu")
                if (settings.blockQuic) add("noQUIC")
                if (settings.tlsFragment && effectiveNode.details.protocol != "firefox") add("Frag")
                if (settings.enableLocalProxy) add("SOCKS/HTTP")
            }.joinToString("/")
            VpnManager.logVpn("VPN connected ($flags) -> ${effectiveNode.countryCode} ${effectiveNode.exitIp}", LogLevel.OK)
            updateNotification(effectiveNode, readyMs.toInt(), 0L, 0L)
            startMonitorLoop()
        } catch (ce: CancellationException) {
            // Superseded: the newer operation owns state and teardown.
            // (The generic catch below used to swallow this and run
            // error teardown over a disconnect/switch.)
            throw ce
        } catch (e: Exception) {
            if (generation.isCurrent(gen)) {
                val msg = e.message ?: e.javaClass.simpleName
                VpnManager.logVpn("VPN start failed: $msg", LogLevel.ERR)
                stopVpnLocked(gen, msg)
            }
        }
    }

    private fun startXrayOnCurrentTun(node: VerifiedNode, configOverride: String? = null): Boolean {
        val pfd = vpnInterface ?: return false
        val settings = ScanManager.state.value.settings
        val configJson = configOverride ?: XrayConfigBuilder.buildVpnConfig(
            details = node.details,
            mtu = settings.vpnMtu,
            routingMode = settings.routingMode,
            dnsPreset = settings.dnsPreset,
            customDohUrl = settings.customDohUrl,
            bypassDomains = settings.bypassDomains,
            blockQuic = settings.blockQuic,
            tlsFragment = settings.tlsFragment,
            enableLocalProxy = settings.enableLocalProxy,
            speedTestPort = VpnManager.speedTestEndpoint.port,
            speedTestUser = VpnManager.speedTestEndpoint.username,
            speedTestPass = VpnManager.speedTestEndpoint.password,
        ) ?: run {
            VpnManager.resetDisconnected("Unsupported config for Xray v26")
            return false
        }
        val ctrl = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun onEmitStatus(p0: Long, p1: String?): Long = 0L
            override fun shutdown(): Long = 0L
            override fun startup(): Long = 0L
        })
        return synchronized(coreLock) {
            stopCoreUnlocked()
            try {
                ctrl.startLoop(configJson, pfd.fd)
                controller = ctrl
                true
            } catch (e: Exception) {
                val msg = (e.message ?: e.javaClass.simpleName).take(200)
                VpnManager.logVpn("VPN Xray error: $msg", LogLevel.ERR)
                VpnManager.resetDisconnected(msg)
                false
            }
        }
    }

    /**
     * Switch body; runs only under [lifecycleMutex] via [submitLifecycle].
     * Xray-to-Xray reuses the TUN. Anything involving Firefox goes
     * through the full establish path: switching TO Firefox used to feed
     * the placeholder node to the Xray config builder, fail with
     * "Unsupported config" and kill the VPN, and switching AWAY left
     * Firefox powered behind the new tunnel.
     */
    private suspend fun switchCoreNodeLocked(gen: Int, next: VerifiedNode, isFailover: Boolean) {
        if (!generation.isCurrent(gen)) return
        // Hard guard (1.2.3): an automatic switch is impossible while the
        // «تعویض خودکار کانفیگ» setting is off, even if a health check
        // started before the user turned it off. Manual switches pass.
        if (isFailover && !ScanManager.state.value.settings.autoFailover) {
            VpnManager.logVpn("Auto-switch is off in Settings — staying on the chosen config", LogLevel.INFO)
            return
        }
        val firefoxInvolved = next.details.protocol == "firefox" ||
            activeNode?.details?.protocol == "firefox" ||
            connectingNode?.details?.protocol == "firefox"
        if (firefoxInvolved || vpnInterface == null) {
            establishAndStartLocked(gen, next)
            return
        }
        speedTestJob?.cancel()
        speedTestJob = null
        connectingNode = next
        if (firefoxPoweredOn) {
            // Powered but not the active node (e.g. an interrupted
            // Firefox connect): never leave it running behind Xray.
            powerOffFirefoxIfNeeded()
            if (!generation.isCurrent(gen)) return
        }
        VpnManager.updateState {
            it.copy(
                status = if (isFailover) VpnStatus.RECONNECTING else VpnStatus.CONNECTING,
                activeNode = next,
                errorMessage = "",
            )
        }
        requestTileRefresh()
        if (!generation.isCurrent(gen)) return
        if (startXrayOnCurrentTun(next)) {
            // Same honesty rule as initial connect: CONNECTING/RECONNECTING
            // until the new node really carries traffic.
            val readyMs = awaitTunnelReady(gen)
            if (!generation.isCurrent(gen)) return
            if (readyMs == null) {
                VpnManager.logVpn("Switched tunnel did not become ready in time", LogLevel.ERR)
                stopVpnLocked(gen, "Tunnel did not become ready — try again or pick another config")
                return
            }
            activeNode = next
            connectingNode = null
            // A successful switch (manual or failover) proves the tunnel
            // healthy again; stale fail counts must not trigger an
            // immediate second failover.
            consecutiveHealthFails = 0
            VpnManager.updateState {
                it.copy(
                    status = VpnStatus.CONNECTED,
                    activeNode = next,
                    pingMs = readyMs.toInt(),
                    failoverCount = if (isFailover) it.failoverCount + 1 else it.failoverCount,
                    errorMessage = "",
                )
            }
            requestTileRefresh()
            val tag = if (isFailover) "Auto-failover" else "VPN switched"
            VpnManager.logVpn("$tag -> ${next.countryCode} ${next.exitIp}", LogLevel.OK)
            val snap = VpnManager.state.value
            updateNotification(next, readyMs.toInt(), snap.rxBytesPerSec, snap.txBytesPerSec)
            if (monitorJob?.isActive != true) startMonitorLoop()
        } else {
            // startXrayOnCurrentTun already set the honest ERROR.
            stopVpnLocked(gen, error = "")
        }
    }

    /** First successful through-tunnel probe delay, or null on timeout/cancel. */
    private suspend fun awaitTunnelReady(gen: Int): Long? =
        ConnectProbe.awaitReady(isCancelled = { !generation.isCurrent(gen) }) {
            val ctrl = synchronized(coreLock) { controller } ?: return@awaitReady -1L
            runCatching { ctrl.measureDelay(DELAY_PROBE_URL) }.getOrDefault(-1L)
        }

    private fun startMonitorLoop() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var ticks = 0
            var idleSeconds = 0
            try {
                while (isActive && vpnInterface != null) {
                    delay(1000L)
                    ticks++
                    val ctrl = synchronized(coreLock) { controller } ?: continue
                    val rawStats = runCatching { ctrl.queryAllOutboundTrafficStats() }.getOrDefault("")
                    val (dTx, dRx) = XrayConfigBuilder.parseTrafficStats(rawStats, "proxy")
                    VpnManager.updateState {
                        val nextRxHist = (it.rxHistory + dRx).takeLast(SPARKLINE_POINTS)
                        val nextTxHist = (it.txHistory + dTx).takeLast(SPARKLINE_POINTS)
                        it.copy(
                            rxBytes = it.rxBytes + dRx,
                            txBytes = it.txBytes + dTx,
                            rxBytesPerSec = dRx,
                            txBytesPerSec = dTx,
                            rxHistory = nextRxHist,
                            txHistory = nextTxHist,
                        )
                    }

                    val idleLimitMin = ScanManager.state.value.settings.idleDisconnectMin
                    if (idleLimitMin > 0) {
                        if (dRx + dTx < 64L) idleSeconds++ else idleSeconds = 0
                        if (idleSeconds >= idleLimitMin * 60) {
                            VpnManager.logVpn("Idle timeout reached (${idleLimitMin}m) — disconnecting", LogLevel.INFO)
                            submitLifecycle { gen -> stopVpnLocked(gen) }
                            return@launch
                        }
                    } else {
                        idleSeconds = 0
                    }

                    val curNode = activeNode
                    if (ticks % 2 == 0 && curNode != null) {
                        val snap = VpnManager.state.value
                        updateNotification(curNode, snap.pingMs, dRx, dTx)
                    }

                    // Periodic health check. It always refreshes the honest
                    // ping, but it may only SWITCH configs when the user
                    // enabled «تعویض خودکار کانفیگ» (auto-failover, default
                    // OFF since 1.2.3). When off we stay on the chosen
                    // config and just report the missed check. Firefox is
                    // probed too (through the Xray SOCKS bridge): it used
                    // to be exempt, so a dead Firefox tunnel showed
                    // CONNECTED forever.
                    if (VpnManager.state.value.status == VpnStatus.CONNECTED && ticks % HEALTH_CHECK_INTERVAL_SEC == 0 && curNode != null) {
                        val delayMs = runCatching { ctrl.measureDelay(DELAY_PROBE_URL) }.getOrDefault(-1L)
                        if (delayMs > 0L) {
                            consecutiveHealthFails = 0
                            VpnManager.updateState { it.copy(pingMs = delayMs.toInt()) }
                            requestTileRefresh()
                        } else {
                            consecutiveHealthFails++
                            val fails = consecutiveHealthFails
                            val failoverEnabled = ScanManager.state.value.settings.autoFailover
                            when {
                                curNode.details.protocol == "firefox" -> {
                                    if (TunnelHealthPolicy.isFirefoxTunnelDead(fails)) {
                                        // No failover candidate exists for
                                        // Firefox (auto-switching would
                                        // change the engine silently), so
                                        // the honest outcome is ERROR —
                                        // even with auto-switch off.
                                        VpnManager.logVpn(
                                            "Firefox VPN tunnel stopped responding ($fails missed health checks) — disconnecting",
                                            LogLevel.ERR,
                                        )
                                        submitLifecycle { gen ->
                                            stopVpnLocked(
                                                gen,
                                                "Firefox VPN tunnel stopped responding — reconnect to try again",
                                            )
                                        }
                                        return@launch
                                    }
                                    VpnManager.updateState { it.copy(pingMs = 0) }
                                    VpnManager.logVpn(
                                        "Firefox VPN health check missed ($fails/${TunnelHealthPolicy.FIREFOX_DEAD_THRESHOLD})",
                                        LogLevel.WARN,
                                    )
                                    requestTileRefresh()
                                }
                                FailoverPolicy.shouldAutoSwitch(failoverEnabled, fails) -> {
                                    VpnManager.logVpn("VPN health check missed ($fails/${FailoverPolicy.FAIL_THRESHOLD}) — auto-switching config", LogLevel.WARN)
                                    val currentKey = curNode.details.dedupKey()
                                    failedKeys.add(currentKey)
                                    // Current node excluded unconditionally,
                                    // not just via the failed set.
                                    val fallback = VpnManager.pickBestCandidate(
                                        excludeKeys = FailoverExclusions.forFailover(failedKeys, currentKey),
                                    )
                                    if (fallback != null) {
                                        submitLifecycle { gen ->
                                            switchCoreNodeLocked(gen, fallback, isFailover = true)
                                        }
                                    } else {
                                        // No fallback: reset the counter so
                                        // we do not retry (and re-log) on
                                        // every single health tick, and
                                        // start a fresh exclusion cycle.
                                        consecutiveHealthFails = 0
                                        failedKeys.clear()
                                        VpnManager.updateState { it.copy(pingMs = 0) }
                                        VpnManager.logVpn("Auto-switch: no alternate config available — staying on the chosen config", LogLevel.WARN)
                                        requestTileRefresh()
                                    }
                                }
                                !failoverEnabled -> {
                                    // Honest state, no silent switch: ping is
                                    // unknown/dead, config stays the user's pick.
                                    VpnManager.updateState { it.copy(pingMs = 0) }
                                    VpnManager.logVpn("VPN health check missed — auto-switch is off, staying on the chosen config", LogLevel.WARN)
                                    requestTileRefresh()
                                }
                                else -> {
                                    VpnManager.logVpn("VPN health check missed ($fails/${FailoverPolicy.FAIL_THRESHOLD})", LogLevel.WARN)
                                }
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Clean exit
            }
        }
    }

    private fun stopCore() {
        synchronized(coreLock) { stopCoreUnlocked() }
    }

    private fun stopCoreUnlocked() {
        val ctrl = controller
        controller = null
        if (ctrl != null) {
            runCatching { if (ctrl.isRunning) ctrl.stopLoop() }
        }
    }

    private fun closeTun() {
        val pfd = vpnInterface
        vpnInterface = null
        runCatching { pfd?.close() }
    }

    /**
     * Awaits Firefox power-off if this service powered it on (active or
     * merely connecting). Non-cancellable: a disconnect must not be
     * dropped halfway by a superseding operation or service destroy,
     * which used to leave Firefox powered with no tunnel. The flag is
     * cleared first so a duplicate call is a no-op.
     */
    private suspend fun powerOffFirefoxIfNeeded() {
        if (!firefoxPoweredOn) return
        firefoxPoweredOn = false
        withContext(NonCancellable) {
            runCatching { app.subscanner.android.firefox.FirefoxCoreManager.setPower(false) }
        }
    }

    /**
     * Teardown body; runs only under [lifecycleMutex] via
     * [submitLifecycle] (or directly from a locked establish/switch
     * body). [error] null = clean disconnect, "" = keep the ERROR state
     * already set by the failing step, anything else = that ERROR.
     * A stale generation does nothing: the superseding operation owns
     * state, foreground and teardown.
     */
    private suspend fun stopVpnLocked(gen: Int, error: String? = null) {
        if (!generation.isCurrent(gen)) return
        speedTestJob?.cancel()
        speedTestJob = null
        monitorJob?.cancel()
        monitorJob = null
        stopCore()
        closeTun()
        activeNode = null
        connectingNode = null
        consecutiveHealthFails = 0
        powerOffFirefoxIfNeeded()
        // A newer start may have been submitted while power-off was
        // awaited; it owns the UI state and foreground from here.
        if (!generation.isCurrent(gen)) return
        when {
            error == null -> {
                VpnManager.resetDisconnected()
                VpnManager.logVpn("VPN disconnected", LogLevel.INFO)
            }
            error.isNotEmpty() -> VpnManager.resetDisconnected(error)
            else -> Unit // keep the ERROR already set
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        requestTileRefresh()
        stopSelf()
    }

    private fun requestTileRefresh() {
        app.subscanner.android.widget.ArminWidget.refresh(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                TileService.requestListeningState(
                    this,
                    ComponentName(this, SubScannerTileService::class.java),
                )
            }
        }
    }

    override fun onRevoke() {
        submitLifecycle { gen -> stopVpnLocked(gen) }
        super.onRevoke()
    }

    override fun onDestroy() {
        generation.invalidate()
        if (firefoxPoweredOn) {
            // The service scope is about to be cancelled; power off on
            // the Firefox manager's own non-cancellable scope instead
            // of dropping it.
            firefoxPoweredOn = false
            app.subscanner.android.firefox.FirefoxCoreManager.powerOffInBackground()
        }
        speedTestJob?.cancel()
        monitorJob?.cancel()
        stopCore()
        closeTun()
        activeNode = null
        connectingNode = null
        scope.cancel()
        if (VpnManager.state.value.status == VpnStatus.CONNECTED ||
            VpnManager.state.value.status == VpnStatus.CONNECTING ||
            VpnManager.state.value.status == VpnStatus.RECONNECTING
        ) {
            VpnManager.resetDisconnected()
            requestTileRefresh()
        }
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "ArminNg VPN",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply { setShowBadge(false) },
                )
            }
        }
    }

    private fun startForegroundCompat(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification(node: VerifiedNode, pingMs: Int, rxBps: Long, txBps: Long, connecting: Boolean = false) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(node, pingMs, rxBps, txBps, connecting))
    }

    private fun buildNotification(node: VerifiedNode, pingMs: Int, rxBps: Long, txBps: Long, connecting: Boolean = false): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val switchIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, SubScannerVpnService::class.java).apply { action = ACTION_NEXT },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SubScannerVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val label = SubParser.extractRemark(node.rawConfig).ifBlank { node.exitIp }.take(28)
        val title = "${node.countryCode} · $label" + if (pingMs > 0) " (${pingMs}ms)" else ""
        val speedText = if (connecting) "Connecting…" else "↓ ${formatRate(rxBps)}  ↑ ${formatRate(txBps)}"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_scan)
            .setContentTitle(title)
            .setContentText(speedText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "Next", switchIntent)
            .addAction(0, "Disconnect", stopIntent)
            .build()
    }

    private fun formatRate(bytesPerSec: Long): String = when {
        bytesPerSec >= 1024L * 1024L -> "%.1f MB/s".format(bytesPerSec / (1024f * 1024f))
        bytesPerSec >= 1024L -> "${bytesPerSec / 1024L} KB/s"
        else -> "$bytesPerSec B/s"
    }
}
