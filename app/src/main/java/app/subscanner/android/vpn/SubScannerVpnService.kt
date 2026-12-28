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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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

    // Bumped on every start/switch/stop so a stale readiness probe can
    // never resurrect CONNECTED after the user disconnected or switched.
    @Volatile
    private var connectGeneration = 0

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        runCatching { Libv2ray.initCoreEnv(applicationContext.filesDir.absolutePath, "") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpnAndSelf()
                return START_NOT_STICKY
            }
            ACTION_SWITCH -> {
                val next = VpnManager.pendingNode ?: return START_STICKY
                scope.launch {
                    switchCoreNode(next, isFailover = false)
                }
                return START_STICKY
            }
            ACTION_RELOAD -> {
                val cur = activeNode ?: return START_STICKY
                scope.launch {
                    VpnManager.logVpn("Reloading tunnel with updated options…", LogLevel.INFO)
                    establishAndStart(cur)
                }
                return START_STICKY
            }
            ACTION_NEXT -> {
                scope.launch {
                    val exclude = HashSet(failedKeys)
                    activeNode?.details?.dedupKey()?.let { exclude.add(it) }
                    val candidate = VpnManager.pickBestCandidate(excludeKeys = exclude)
                        ?: VpnManager.pickBestCandidate(excludeKeys = activeNode?.let { setOf(it.details.dedupKey()) } ?: emptySet())
                    if (candidate != null) {
                        failedKeys.add(activeNode?.details?.dedupKey().orEmpty())
                        switchCoreNode(candidate, isFailover = false)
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
                val node = VpnManager.pendingNode ?: when {
                    engine == app.subscanner.android.core.VpnEngine.FIREFOX ->
                        VpnManager.firefoxPlaceholderNode()
                    app.subscanner.android.core.FreeEngineMode.fromEngine(engine) != null ->
                        VpnManager.freeEnginePlaceholderNode(
                            app.subscanner.android.core.FreeEngineMode.fromEngine(engine)!!,
                        )
                    else -> VpnManager.pickBestCandidate()
                }
                if (node == null) {
                    VpnManager.resetDisconnected("No verified or pinned node available")
                    requestTileRefresh()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat(buildNotification(node, 0, 0L, 0L, connecting = true))
                scope.launch {
                    establishAndStart(node)
                }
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
        val gen = connectGeneration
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
                        if (gen == connectGeneration) {
                            VpnManager.updateState { it.copy(speedPhase = phase) }
                        }
                    },
                    onProgressBytes = { chunk ->
                        if (gen == connectGeneration) {
                            VpnManager.updateState {
                                it.copy(speedTestBytes = it.speedTestBytes + chunk)
                            }
                        }
                    },
                )
                if (gen != connectGeneration) return@launch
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
                if (gen == connectGeneration) {
                    VpnManager.updateState { it.copy(speedPhase = SpeedTestPhase.IDLE) }
                }
                throw e
            } catch (e: Exception) {
                if (gen != connectGeneration) return@launch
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

    private suspend fun establishAndStart(node: VerifiedNode) {
        speedTestJob?.cancel()
        speedTestJob = null
        val gen = ++connectGeneration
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
                if (!ready) {
                    val err = app.subscanner.android.firefox.FirefoxCoreManager.state.value.coreError.ifBlank { "Firefox engine unavailable" }
                    VpnManager.resetDisconnected(err)
                    requestTileRefresh()
                    stopSelf()
                    return
                }
                val fxState = app.subscanner.android.firefox.FirefoxCoreManager.state.value
                if (!fxState.hasAccount) {
                    VpnManager.resetDisconnected("Sign in to a Firefox Account first")
                    requestTileRefresh()
                    stopSelf()
                    return
                }
                app.subscanner.android.firefox.FirefoxCoreManager.setPower(true).onFailure { e ->
                    VpnManager.resetDisconnected(e.message ?: "Firefox VPN power-on failed")
                    requestTileRefresh()
                    stopSelf()
                    return
                }
                val socksEndpoint = app.subscanner.android.firefox.FirefoxCoreManager.waitForProxyAddress(22_000L)
                if (socksEndpoint == null) {
                    val msg = app.subscanner.android.firefox.FirefoxCoreManager.state.value.phaseMessage
                        .ifBlank { "Firefox VPN proxy timeout" }
                    VpnManager.resetDisconnected(msg)
                    requestTileRefresh()
                    stopSelf()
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
            }

            val freeMode = app.subscanner.android.core.FreeEngineMode.fromProtocol(node.details.protocol)
            if (freeMode != null) {
                VpnManager.logVpn("Starting ${freeMode.protocol} free engine…", LogLevel.INFO)
                val err = app.subscanner.android.freeengine.AetherEngineManager.start(
                    context = this,
                    mode = freeMode,
                    torTransport = settings.torTransport,
                    torCustomBridges = settings.torCustomBridges,
                    psiphonRegion = settings.psiphonRegion,
                    onLog = { msg -> VpnManager.logVpn(msg, LogLevel.INFO) },
                )
                if (err != null) {
                    VpnManager.resetDisconnected(err)
                    requestTileRefresh()
                    stopSelf()
                    return
                }
                effectiveNode = VpnManager.freeEnginePlaceholderNode(freeMode)
                bridgeConfigJson = XrayConfigBuilder.buildSocksBridgeVpnConfig(
                    socksHost = app.subscanner.android.core.FreeEngines.SOCKS_HOST,
                    socksPort = freeMode.socksPort,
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

            if (settings.splitTunnelMode == app.subscanner.android.core.SplitTunnelMode.ALLOW_ONLY &&
                settings.splitTunnelPackages.isNotEmpty()
            ) {
                for (pkg in settings.splitTunnelPackages) {
                    if (pkg.isNotBlank() && pkg != packageName) {
                        runCatching { builder.addAllowedApplication(pkg) }
                    }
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

            val oldFd = vpnInterface
            val pfd = builder.establish() ?: run {
                app.subscanner.android.freeengine.AetherEngineManager.stop()
                VpnManager.resetDisconnected("VPN permission revoked or TUN unavailable")
                requestTileRefresh()
                stopSelf()
                return
            }
            vpnInterface = pfd
            runCatching { oldFd?.close() }

            if (!startXrayOnCurrentTun(effectiveNode, bridgeConfigJson)) {
                app.subscanner.android.freeengine.AetherEngineManager.stop()
                closeTun()
                requestTileRefresh()
                stopSelf()
                return
            }

            // Honest state: startLoop returning only means the core process
            // is up; traffic flows seconds later. Stay CONNECTING until the
            // first real probe through the tunnel succeeds.
            updateNotification(effectiveNode, 0, 0L, 0L, connecting = true)
            // Free engines bind SOCKS only once validated/ready, and
            // AetherEngineManager.start already waited the full engine
            // budget; the through-tunnel probe only needs a short cap.
            val readyTimeoutMs = app.subscanner.android.core.FreeEngineMode
                .fromProtocol(effectiveNode.details.protocol)
                ?.let { 90_000L }
                ?: app.subscanner.android.core.ConnectProbe.READY_TIMEOUT_MS
            val readyMs = awaitTunnelReady(gen, readyTimeoutMs)
            if (gen != connectGeneration) return
            if (readyMs == null) {
                VpnManager.logVpn("Tunnel did not become ready in time", LogLevel.ERR)
                val engineLog = app.subscanner.android.freeengine.AetherEngineManager.lastLogLine()
                VpnManager.resetDisconnected(
                    if (engineLog.isBlank()) {
                        "Tunnel did not become ready — try again or pick another config"
                    } else {
                        "Tunnel did not become ready: $engineLog"
                    },
                )
                requestTileRefresh()
                stopCore()
                closeTun()
                app.subscanner.android.freeengine.AetherEngineManager.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            activeNode = effectiveNode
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
                app.subscanner.android.core.FreeEngineMode
                    .fromProtocol(effectiveNode.details.protocol)
                    ?.let { add(it.protocol.uppercase()) }
                add(settings.routingMode.name)
                add(settings.dnsPreset.label)
                add("MTU:$safeMtu")
                if (settings.blockQuic) add("noQUIC")
                if (settings.tlsFragment &&
                    !app.subscanner.android.core.FreeEngines.isPlaceholder(effectiveNode.details.protocol)
                ) add("Frag")
                if (settings.enableLocalProxy) add("SOCKS/HTTP")
            }.joinToString("/")
            VpnManager.logVpn("VPN connected ($flags) -> ${effectiveNode.countryCode} ${effectiveNode.exitIp}", LogLevel.OK)
            updateNotification(effectiveNode, readyMs.toInt(), 0L, 0L)
            startMonitorLoop()
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            VpnManager.logVpn("VPN start failed: $msg", LogLevel.ERR)
            VpnManager.resetDisconnected(msg)
            requestTileRefresh()
            stopCore()
            closeTun()
            app.subscanner.android.freeengine.AetherEngineManager.stop()
            stopSelf()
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

    private suspend fun switchCoreNode(next: VerifiedNode, isFailover: Boolean) {
        // Hard guard (1.2.3): an automatic switch is impossible while the
        // «تعویض خودکار کانفیگ» setting is off, even if a health check
        // started before the user turned it off. Manual switches pass.
        if (isFailover && !ScanManager.state.value.settings.autoFailover) {
            VpnManager.logVpn("Auto-switch is off in Settings — staying on the chosen config", LogLevel.INFO)
            return
        }
        if (vpnInterface == null ||
            app.subscanner.android.core.FreeEngines.isPlaceholder(next.details.protocol) ||
            app.subscanner.android.core.FreeEngines.isPlaceholder(activeNode?.details?.protocol.orEmpty())
        ) {
            // Engine placeholders own an external process; switching to or
            // from one is a full establish, not an Xray core swap.
            stopCore()
            closeTun()
            app.subscanner.android.freeengine.AetherEngineManager.stop()
            establishAndStart(next)
            return
        }
        speedTestJob?.cancel()
        speedTestJob = null
        val gen = ++connectGeneration
        VpnManager.updateState {
            it.copy(
                status = if (isFailover) VpnStatus.RECONNECTING else VpnStatus.CONNECTING,
                activeNode = next,
                errorMessage = "",
            )
        }
        requestTileRefresh()
        if (startXrayOnCurrentTun(next)) {
            // Same honesty rule as initial connect: CONNECTING/RECONNECTING
            // until the new node really carries traffic.
            val readyMs = awaitTunnelReady(gen)
            if (gen != connectGeneration) return
            if (readyMs == null) {
                VpnManager.logVpn("Switched tunnel did not become ready in time", LogLevel.ERR)
                VpnManager.resetDisconnected("Tunnel did not become ready — try again or pick another config")
                requestTileRefresh()
                stopVpnAndSelf(keepError = true)
                return
            }
            activeNode = next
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
        } else {
            stopVpnAndSelf(keepError = true)
        }
    }

    /** First successful through-tunnel probe delay, or null on timeout/cancel. */
    private suspend fun awaitTunnelReady(
        gen: Int,
        timeoutMs: Long = ConnectProbe.READY_TIMEOUT_MS,
    ): Long? =
        ConnectProbe.awaitReady(timeoutMs = timeoutMs, isCancelled = { gen != connectGeneration }) {
            val ctrl = synchronized(coreLock) { controller } ?: return@awaitReady -1L
            runCatching { ctrl.measureDelay(DELAY_PROBE_URL) }.getOrDefault(-1L)
        }

    private fun startMonitorLoop() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var ticks = 0
            var consecutiveFails = 0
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
                            stopVpnAndSelf()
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
                    // config and just report the missed check.
                    if (VpnManager.state.value.status == VpnStatus.CONNECTED && ticks % HEALTH_CHECK_INTERVAL_SEC == 0 && curNode != null && !app.subscanner.android.core.FreeEngines.isPlaceholder(curNode.details.protocol)) {
                        val delayMs = runCatching { ctrl.measureDelay(DELAY_PROBE_URL) }.getOrDefault(-1L)
                        if (delayMs > 0L) {
                            consecutiveFails = 0
                            VpnManager.updateState { it.copy(pingMs = delayMs.toInt()) }
                            requestTileRefresh()
                        } else {
                            consecutiveFails++
                            val failoverEnabled = ScanManager.state.value.settings.autoFailover
                            if (FailoverPolicy.shouldAutoSwitch(failoverEnabled, consecutiveFails)) {
                                VpnManager.logVpn("VPN health check missed ($consecutiveFails/${FailoverPolicy.FAIL_THRESHOLD}) — auto-switching config", LogLevel.WARN)
                                failedKeys.add(curNode.details.dedupKey())
                                val fallback = VpnManager.pickBestCandidate(excludeKeys = failedKeys)
                                if (fallback != null) {
                                    consecutiveFails = 0
                                    switchCoreNode(fallback, isFailover = true)
                                } else {
                                    failedKeys.clear()
                                }
                            } else if (!failoverEnabled) {
                                // Honest state, no silent switch: ping is
                                // unknown/dead, config stays the user's pick.
                                VpnManager.updateState { it.copy(pingMs = 0) }
                                VpnManager.logVpn("VPN health check missed — auto-switch is off, staying on the chosen config", LogLevel.WARN)
                                requestTileRefresh()
                            } else {
                                VpnManager.logVpn("VPN health check missed ($consecutiveFails/${FailoverPolicy.FAIL_THRESHOLD})", LogLevel.WARN)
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

    private fun stopVpnAndSelf(keepError: Boolean = false) {
        connectGeneration++
        speedTestJob?.cancel()
        speedTestJob = null
        val wasFirefox = activeNode?.details?.protocol == "firefox"
        monitorJob?.cancel()
        monitorJob = null
        stopCore()
        closeTun()
        app.subscanner.android.freeengine.AetherEngineManager.stop()
        activeNode = null
        if (wasFirefox) {
            scope.launch {
                runCatching { app.subscanner.android.firefox.FirefoxCoreManager.setPower(false) }
            }
        }
        if (!keepError) {
            VpnManager.resetDisconnected()
            VpnManager.logVpn("VPN disconnected", LogLevel.INFO)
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
        stopVpnAndSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        speedTestJob?.cancel()
        monitorJob?.cancel()
        stopCore()
        closeTun()
        app.subscanner.android.freeengine.AetherEngineManager.stop()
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
