package app.subscanner.android.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import app.subscanner.android.MainActivity
import app.subscanner.android.R
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.LogLevel
import app.subscanner.android.core.SubParser
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.VpnEngine
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.core.XrayConfigBuilder
import app.subscanner.android.firefox.FirefoxCoreManager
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

class SubScannerVpnService : VpnService() {

    companion object {
        const val ACTION_START = "app.subscanner.android.vpn.START"
        const val ACTION_SWITCH = "app.subscanner.android.vpn.SWITCH"
        const val ACTION_NEXT = "app.subscanner.android.vpn.NEXT"
        const val ACTION_PING = "app.subscanner.android.vpn.PING"
        const val ACTION_RELOAD = "app.subscanner.android.vpn.RELOAD"
        const val ACTION_STOP = "app.subscanner.android.vpn.STOP"
        private const val CHANNEL_ID = "subscanner_vpn_channel"
        private const val NOTIF_ID = 2002
        private const val DELAY_PROBE_URL = "https://www.gstatic.com/generate_204"
        private const val HEALTH_CHECK_INTERVAL_SEC = 15
        private const val SPARKLINE_POINTS = 30
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val sessionGen = AtomicLong(0L)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var controller: CoreController? = null
    private var activeActionJob: Job? = null
    private var monitorJob: Job? = null
    private var activeNode: VerifiedNode? = null
    private val failedKeys: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val coreLock = Any()

    override fun onCreate() {
        super.onCreate()
        ScanManager.init(this)
        ensureChannel()
        runCatching { Libv2ray.initCoreEnv(applicationContext.filesDir.absolutePath, "") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val gen = sessionGen.incrementAndGet()
                activeActionJob?.cancel()
                activeActionJob = scope.launch {
                    lifecycleMutex.withLock {
                        if (gen == sessionGen.get()) {
                            stopVpnAndSelfUnlocked(keepError = false)
                        }
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_SWITCH -> {
                val next = VpnManager.pendingNode ?: return START_STICKY
                val gen = sessionGen.incrementAndGet()
                activeActionJob?.cancel()
                activeActionJob = scope.launch {
                    lifecycleMutex.withLock {
                        if (gen == sessionGen.get()) {
                            switchCoreNodeUnlocked(next, isFailover = false, expectedGen = gen)
                        }
                    }
                }
                return START_STICKY
            }
            ACTION_RELOAD -> {
                val cur = activeNode ?: return START_STICKY
                val gen = sessionGen.incrementAndGet()
                activeActionJob?.cancel()
                activeActionJob = scope.launch {
                    lifecycleMutex.withLock {
                        if (gen == sessionGen.get()) {
                            VpnManager.logVpn("Reloading tunnel with updated options…", LogLevel.INFO)
                            establishAndStartUnlocked(cur, expectedGen = gen)
                        }
                    }
                }
                return START_STICKY
            }
            ACTION_NEXT -> {
                val gen = sessionGen.incrementAndGet()
                activeActionJob?.cancel()
                activeActionJob = scope.launch {
                    lifecycleMutex.withLock {
                        if (gen != sessionGen.get()) return@withLock
                        val exclude = HashSet(failedKeys)
                        activeNode?.details?.dedupKey()?.let { exclude.add(it) }
                        val candidate = VpnManager.pickBestCandidate(excludeKeys = exclude)
                            ?: VpnManager.pickBestCandidate(
                                excludeKeys = activeNode?.let { setOf(it.details.dedupKey()) } ?: emptySet(),
                            )
                        if (candidate != null) {
                            failedKeys.add(activeNode?.details?.dedupKey().orEmpty())
                            switchCoreNodeUnlocked(candidate, isFailover = false, expectedGen = gen)
                        } else {
                            VpnManager.logVpn("No alternate node available to switch", LogLevel.WARN)
                        }
                    }
                }
                return START_STICKY
            }
            ACTION_PING -> {
                scope.launch { runManualPing() }
                return START_STICKY
            }
            else -> {
                val engine = ScanManager.state.value.settings.vpnEngine
                val node = VpnManager.pendingNode ?: if (engine == VpnEngine.FIREFOX) {
                    VpnManager.firefoxPlaceholderNode()
                } else {
                    VpnManager.pickBestCandidate()
                }
                // Always satisfy Android 12+ startForegroundService contract before any early stopSelf()
                startForegroundCompat(buildNotification(node, 0, 0L, 0L))
                if (node == null) {
                    VpnManager.resetDisconnected("No verified or pinned node available")
                    requestTileRefresh()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                val gen = sessionGen.incrementAndGet()
                activeActionJob?.cancel()
                activeActionJob = scope.launch {
                    lifecycleMutex.withLock {
                        if (gen == sessionGen.get()) {
                            establishAndStartUnlocked(node, expectedGen = gen)
                        }
                    }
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

    private fun isPortAvailable(port: Int): Boolean {
        return runCatching {
            ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use { true }
        }.getOrDefault(false)
    }

    private fun resolveLocalProxyPorts(): Pair<Int, Int> {
        val socks = if (isPortAvailable(10808)) 10808 else allocateEphemeralPort()
        val http = if (isPortAvailable(10809) && socks != 10809) 10809 else allocateEphemeralPort(exclude = socks)
        return socks to http
    }

    private fun allocateEphemeralPort(exclude: Int = -1): Int {
        repeat(5) {
            val port = runCatching {
                ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            }.getOrDefault(-1)
            if (port > 1024 && port != exclude) return port
        }
        return -1
    }

    private suspend fun verifyLiveTunnel(isFirefox: Boolean, expectedGen: Long): Int {
        val attempts = if (isFirefox) 3 else 2
        repeat(attempts) { attempt ->
            if (expectedGen != sessionGen.get()) return -1
            delay(if (attempt == 0) 260L else 450L)
            if (expectedGen != sessionGen.get()) return -1
            val ctrl = synchronized(coreLock) { controller } ?: return -1
            val delayMs = runCatching { ctrl.measureDelay(DELAY_PROBE_URL) }.getOrDefault(-1L)
            if (delayMs > 0L) return delayMs.toInt()
        }
        return -1
    }

    private suspend fun establishAndStartUnlocked(node: VerifiedNode, expectedGen: Long) {
        val prevWasFirefox = activeNode?.details?.protocol == "firefox"
        val nextIsFirefox = node.details.protocol == "firefox"

        try {
            if (expectedGen != sessionGen.get()) return
            failedKeys.clear()
            monitorJob?.cancel()
            monitorJob = null

            // Switching from Firefox to Xray: power down Firefox cleanly
            if (prevWasFirefox && !nextIsFirefox) {
                runCatching { FirefoxCoreManager.setPower(false) }
            }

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
            val (localSocks, localHttp) = if (settings.enableLocalProxy) resolveLocalProxyPorts() else (10808 to 10809)
            if (settings.enableLocalProxy && (localSocks != 10808 || localHttp != 10809)) {
                VpnManager.logVpn("Local proxy fallback ports: SOCKS5 $localSocks, HTTP $localHttp", LogLevel.INFO)
            }

            var bridgeConfigJson: String? = null
            var effectiveNode = node

            if (nextIsFirefox) {
                VpnManager.logVpn("Starting Firefox VPN engine…", LogLevel.INFO)
                val ready = FirefoxCoreManager.ensureRunning(this)
                if (expectedGen != sessionGen.get()) return
                if (!ready) {
                    val err = FirefoxCoreManager.state.value.coreError.ifBlank { "Firefox engine unavailable" }
                    failAndStopUnlocked(err)
                    return
                }
                val fxState = FirefoxCoreManager.state.value
                if (!fxState.hasAccount) {
                    failAndStopUnlocked("Sign in to a Firefox Account first")
                    return
                }
                FirefoxCoreManager.setPower(true).onFailure { e ->
                    failAndStopUnlocked(e.message ?: "Firefox VPN power-on failed")
                    return
                }
                val socksEndpoint = FirefoxCoreManager.waitForProxyAddress(22_000L)
                if (expectedGen != sessionGen.get()) {
                    runCatching { FirefoxCoreManager.setPower(false) }
                    return
                }
                if (socksEndpoint == null) {
                    val msg = FirefoxCoreManager.state.value.phaseMessage
                        .ifBlank { "Firefox VPN proxy timeout" }
                    failAndStopUnlocked(msg)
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
                    localSocksPort = localSocks,
                    localHttpPort = localHttp,
                )
            }

            if (expectedGen != sessionGen.get()) return

            // Build dual-stack IPv4 + IPv6 Android TUN interface so IPv6 traffic & DNS cannot leak
            val builder = Builder()
                .setSession("ArminNg VPN")
                .setMtu(safeMtu)
                .addAddress("10.0.85.1", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(settings.dnsPreset.ip)
                .addDnsServer(if (settings.dnsPreset.ip == "1.1.1.1") "8.8.8.8" else "1.1.1.1")

            runCatching {
                builder.addAddress("fd00:85::1", 126)
                builder.addRoute("::", 0)
                builder.addDnsServer(settings.dnsPreset.ipv6)
                builder.addDnsServer(
                    if (settings.dnsPreset.ipv6 == "2606:4700:4700::1111") "2001:4860:4860::8888" else "2606:4700:4700::1111",
                )
            }

            if (settings.splitTunnelMode == app.subscanner.android.core.SplitTunnelMode.ALLOW_ONLY &&
                settings.splitTunnelPackages.isNotEmpty()
            ) {
                for (pkg in settings.splitTunnelPackages) {
                    if (pkg.isNotBlank() && pkg != packageName) {
                        runCatching { builder.addAllowedApplication(pkg) }
                    }
                }
            } else {
                // Critical: never route ArminNg's own outbound proxy sockets (or libarmancore.so) back through TUN!
                runCatching { builder.addDisallowedApplication(packageName) }
                for (pkg in settings.splitTunnelPackages) {
                    if (pkg.isNotBlank() && pkg != packageName) {
                        runCatching { builder.addDisallowedApplication(pkg) }
                    }
                }
            }

            val oldFd = vpnInterface
            val pfd = builder.establish() ?: run {
                failAndStopUnlocked("VPN permission revoked or TUN unavailable")
                return
            }
            vpnInterface = pfd
            runCatching { oldFd?.close() }

            if (!startXrayOnCurrentTun(effectiveNode, bridgeConfigJson, localSocks, localHttp)) {
                closeTun()
                requestTileRefresh()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            // Honest in-tunnel verification before claiming CONNECTED
            val verifiedPing = verifyLiveTunnel(isFirefox = nextIsFirefox, expectedGen = expectedGen)
            if (expectedGen != sessionGen.get()) return
            if (verifiedPing <= 0) {
                VpnManager.logVpn("Tunnel verification failed (node unreachable)", LogLevel.ERR)
                if (nextIsFirefox) runCatching { FirefoxCoreManager.setPower(false) }
                failAndStopUnlocked("Tunnel verification failed (node unreachable)")
                return
            }

            activeNode = effectiveNode
            val now = System.currentTimeMillis()
            VpnManager.updateState {
                it.copy(
                    status = VpnStatus.CONNECTED,
                    activeNode = effectiveNode,
                    pingMs = verifiedPing,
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
                if (nextIsFirefox) add("FIREFOX")
                add(settings.routingMode.name)
                add(settings.dnsPreset.label)
                add("MTU:$safeMtu")
                add("IPv4+v6")
                if (settings.blockQuic) add("noQUIC")
                if (settings.tlsFragment && !nextIsFirefox) add("Frag")
                if (settings.enableLocalProxy) add("SOCKS:$localSocks/HTTP:$localHttp")
            }.joinToString("/")
            VpnManager.logVpn("VPN connected ($flags) -> ${effectiveNode.countryCode} ${effectiveNode.exitIp} (${verifiedPing}ms)", LogLevel.OK)
            updateNotification(effectiveNode, verifiedPing, 0L, 0L)
            startMonitorLoop(expectedGen)
        } catch (_: CancellationException) {
            // Cancelled cleanly by a newer command or STOP
        } catch (e: Exception) {
            if (expectedGen != sessionGen.get()) return
            val msg = e.message ?: e.javaClass.simpleName
            VpnManager.logVpn("VPN start failed: $msg", LogLevel.ERR)
            failAndStopUnlocked(msg)
        }
    }

    private fun failAndStopUnlocked(errorMsg: String) {
        monitorJob?.cancel()
        monitorJob = null
        stopCore()
        closeTun()
        activeNode = null
        VpnManager.resetDisconnected(errorMsg)
        requestTileRefresh()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startXrayOnCurrentTun(
        node: VerifiedNode,
        configOverride: String? = null,
        localSocksPort: Int = 10808,
        localHttpPort: Int = 10809,
    ): Boolean {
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
            localSocksPort = localSocksPort,
            localHttpPort = localHttpPort,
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

    private suspend fun switchCoreNodeUnlocked(next: VerifiedNode, isFailover: Boolean, expectedGen: Long) {
        val currentIsFirefox = activeNode?.details?.protocol == "firefox"
        val targetIsFirefox = next.details.protocol == "firefox"
        // Switching to/from Firefox or without an existing TUN requires full establishAndStartUnlocked
        if (vpnInterface == null || currentIsFirefox || targetIsFirefox) {
            establishAndStartUnlocked(next, expectedGen)
            return
        }

        VpnManager.updateState {
            it.copy(
                status = if (isFailover) VpnStatus.RECONNECTING else VpnStatus.CONNECTING,
                activeNode = next,
                errorMessage = "",
            )
        }
        requestTileRefresh()
        val settings = ScanManager.state.value.settings
        val (localSocks, localHttp) = if (settings.enableLocalProxy) resolveLocalProxyPorts() else (10808 to 10809)
        if (startXrayOnCurrentTun(next, null, localSocks, localHttp)) {
            val verifiedPing = verifyLiveTunnel(isFirefox = false, expectedGen = expectedGen)
            if (expectedGen != sessionGen.get()) return
            if (verifiedPing <= 0) {
                VpnManager.logVpn("Switched node failed verification: ${next.countryCode} ${next.exitIp}", LogLevel.WARN)
                failAndStopUnlocked("Switched node unreachable")
                return
            }
            activeNode = next
            VpnManager.updateState {
                it.copy(
                    status = VpnStatus.CONNECTED,
                    activeNode = next,
                    pingMs = verifiedPing,
                    failoverCount = if (isFailover) it.failoverCount + 1 else it.failoverCount,
                    errorMessage = "",
                )
            }
            requestTileRefresh()
            val tag = if (isFailover) "Auto-failover" else "VPN switched"
            VpnManager.logVpn("$tag -> ${next.countryCode} ${next.exitIp} (${verifiedPing}ms)", LogLevel.OK)
            val snap = VpnManager.state.value
            updateNotification(next, verifiedPing, snap.rxBytesPerSec, snap.txBytesPerSec)
            if (monitorJob == null || monitorJob?.isActive != true) {
                startMonitorLoop(expectedGen)
            }
        } else {
            stopVpnAndSelfUnlocked(keepError = true)
        }
    }

    private fun startMonitorLoop(expectedGen: Long) {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var ticks = 0
            var consecutiveFails = 0
            var idleSeconds = 0
            try {
                while (isActive && vpnInterface != null && expectedGen == sessionGen.get()) {
                    delay(1000L)
                    if (expectedGen != sessionGen.get()) return@launch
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
                            lifecycleMutex.withLock {
                                if (expectedGen == sessionGen.get()) {
                                    stopVpnAndSelfUnlocked(keepError = false)
                                }
                            }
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

                    val failoverEnabled = ScanManager.state.value.settings.autoFailover
                    if (failoverEnabled && ticks % HEALTH_CHECK_INTERVAL_SEC == 0 && curNode != null && curNode.details.protocol != "firefox") {
                        val delayMs = runCatching { ctrl.measureDelay(DELAY_PROBE_URL) }.getOrDefault(-1L)
                        if (delayMs > 0L) {
                            consecutiveFails = 0
                            VpnManager.updateState { it.copy(pingMs = delayMs.toInt()) }
                            requestTileRefresh()
                        } else {
                            consecutiveFails++
                            VpnManager.logVpn("VPN health check missed ($consecutiveFails/2)", LogLevel.WARN)
                            if (consecutiveFails >= 2) {
                                failedKeys.add(curNode.details.dedupKey())
                                val fallback = VpnManager.pickBestCandidate(excludeKeys = failedKeys)
                                if (fallback != null) {
                                    consecutiveFails = 0
                                    lifecycleMutex.withLock {
                                        if (expectedGen == sessionGen.get()) {
                                            switchCoreNodeUnlocked(fallback, isFailover = true, expectedGen = expectedGen)
                                        }
                                    }
                                } else {
                                    failedKeys.clear()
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

    private suspend fun stopVpnAndSelfUnlocked(keepError: Boolean = false) {
        val wasFirefox = activeNode?.details?.protocol == "firefox"
        monitorJob?.cancel()
        monitorJob = null
        stopCore()
        closeTun()
        activeNode = null
        if (wasFirefox) {
            runCatching { FirefoxCoreManager.setPower(false) }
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
        val gen = sessionGen.incrementAndGet()
        activeActionJob?.cancel()
        activeActionJob = scope.launch {
            lifecycleMutex.withLock {
                if (gen == sessionGen.get()) {
                    stopVpnAndSelfUnlocked(keepError = false)
                }
            }
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        sessionGen.incrementAndGet()
        val wasFirefox = activeNode?.details?.protocol == "firefox"
        activeActionJob?.cancel()
        monitorJob?.cancel()
        stopCore()
        closeTun()
        if (wasFirefox) {
            FirefoxCoreManager.stop()
        }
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

    private fun updateNotification(node: VerifiedNode, pingMs: Int, rxBps: Long, txBps: Long) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(node, pingMs, rxBps, txBps))
    }

    private fun buildNotification(node: VerifiedNode?, pingMs: Int, rxBps: Long, txBps: Long): Notification {
        val isFa = ScanManager.state.value.settings.language == AppLanguage.FA
        val nextLabel = if (isFa) "نود بعدی" else "Next"
        val disconnectLabel = if (isFa) "قطع اتصال" else "Disconnect"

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

        val title = if (node != null) {
            val label = SubParser.extractRemark(node.rawConfig).ifBlank { node.exitIp }.take(28)
            "${node.countryCode} · $label" + if (pingMs > 0) " (${pingMs}ms)" else ""
        } else {
            if (isFa) "ArminNg · در حال اتصال…" else "ArminNg · Connecting…"
        }
        val speedText = if (node != null) {
            "↓ ${formatRate(rxBps)}  ↑ ${formatRate(txBps)}"
        } else {
            if (isFa) "آماده‌سازی تونل…" else "Preparing tunnel…"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_scan)
            .setContentTitle(title)
            .setContentText(speedText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
        if (node != null && node.details.protocol != "firefox") {
            builder.addAction(0, nextLabel, switchIntent)
        }
        builder.addAction(0, disconnectLabel, stopIntent)
        return builder.build()
    }

    private fun formatRate(bytesPerSec: Long): String = when {
        bytesPerSec >= 1024L * 1024L -> "%.1f MB/s".format(bytesPerSec / (1024f * 1024f))
        bytesPerSec >= 1024L -> "${bytesPerSec / 1024L} KB/s"
        else -> "$bytesPerSec B/s"
    }
}