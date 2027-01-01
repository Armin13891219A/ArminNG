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
import app.subscanner.android.core.ConnectProbe
import app.subscanner.android.core.FailoverPolicy
import app.subscanner.android.core.LogLevel
import app.subscanner.android.core.SpeedTest
import app.subscanner.android.core.SpeedTestPhase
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
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections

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

    private val lifecycleMutex = Mutex()
    private val submitLock = Any()
    private var lifecycleJob: Job? = null

    private val generation = GenerationGuard()

    @Volatile
    private var connectingNode: VerifiedNode? = null

    @Volatile
    private var firefoxPoweredOn = false

    /** mihomo daemon for the VPN bridge (null until first mihomo connect). */
    @Volatile
    private var mihomoCore: app.subscanner.android.mihomo.MihomoCoreManager? = null

    @Volatile
    private var mihomoRunning = false

    /** Suppresses identical repeated mihomo dial-error log lines. */
    private val mihomoLogDeduper = app.subscanner.android.mihomo.MihomoLogDeduper()

    /** Engine running the current tunnel; mirrors VpnUiState.activeEngine. */
    @Volatile
    private var activeEngine: app.subscanner.android.core.VpnEngine? = null

    @Volatile
    private var consecutiveHealthFails = 0

    private fun submitLifecycle(block: suspend (Int) -> Unit) {
        synchronized(submitLock) {
            val gen = generation.next()
            val prev = lifecycleJob
            lifecycleJob = scope.launch {
                try {
                    prev?.cancelAndJoin()
                    lifecycleMutex.withLock { block(gen) }
                } catch (_: CancellationException) {
                    // Superseded by a newer operation.
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ScanManager.init(this)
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
                    val cur = activeNode ?: connectingNode
                    if (cur != null) {
                        VpnManager.logVpn("Reloading tunnel with updated options…", LogLevel.INFO)
                        establishAndStartLocked(gen, cur)
                    }
                }
                return START_STICKY
            }
            ACTION_NEXT -> {
                // Pick the candidate BEFORE submitLifecycle: submitting
                // cancels the in-flight connect, so a no-candidate tap must
                // never reach it — the current attempt stays untouched and
                // the status stays honest. Exclusions cover the connected
                // node, the node still connecting, the pending node and
                // the node the UI shows (rapid taps update the UI first).
                val currentKeys = arrayOf(
                    activeNode?.details?.dedupKey(),
                    connectingNode?.details?.dedupKey(),
                    VpnManager.pendingNode?.details?.dedupKey(),
                    VpnManager.state.value.activeNode?.details?.dedupKey(),
                )
                val candidate = VpnManager.pickBestCandidate(
                    excludeKeys = NextNodePolicy.exclusionKeys(failedKeys, *currentKeys),
                ) ?: VpnManager.pickBestCandidate(
                    excludeKeys = NextNodePolicy.exclusionKeys(emptySet(), *currentKeys),
                )
                if (candidate == null) {
                    VpnManager.logVpn("No alternate node available to switch", LogLevel.WARN)
                    return START_STICKY
                }
                for (key in currentKeys) {
                    if (!key.isNullOrBlank()) failedKeys.add(key)
                }
                // Honest UI immediately: connecting to the candidate, not
                // still showing the abandoned node. submitLifecycle then
                // cancels the in-flight attempt for real (cancelAndJoin +
                // generation guard) before switching.
                VpnManager.updateState {
                    it.copy(
                        status = VpnStatus.CONNECTING,
                        activeNode = candidate,
                        pingMs = candidate.pingMs,
                        errorMessage = "",
                    )
                }
                submitLifecycle { gen ->
                    switchCoreNodeLocked(gen, candidate, isFailover = false)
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
                // Always satisfy Android 12+ startForegroundService contract before any early stopSelf()
                startForegroundCompat(buildNotification(node, 0, 0L, 0L, connecting = true))
                if (node == null) {
                    VpnManager.resetDisconnected("No verified or pinned node available")
                    requestTileRefresh()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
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

    private fun isPortAvailable(port: Int): Boolean {
        return runCatching {
            ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use { true }
        }.getOrDefault(false)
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

    private fun resolveLocalProxyPorts(): Pair<Int, Int> {
        val socks = if (isPortAvailable(10808)) 10808 else allocateEphemeralPort()
        val http = if (isPortAvailable(10809) && socks != 10809) 10809 else allocateEphemeralPort(exclude = socks)
        return socks to http
    }

    private suspend fun establishAndStartLocked(gen: Int, node: VerifiedNode) {
        if (!generation.isCurrent(gen)) return
        speedTestJob?.cancel()
        speedTestJob = null
        connectingNode = node
        stopMihomo()
        // Engine switch / reload: the previous engine's core must stop
        // before the new one starts (Firefox power-on can take seconds,
        // and traffic must not keep flowing through the old engine while
        // the UI already says CONNECTING on the new one).
        stopCore()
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
            val (localSocks, localHttp) = if (settings.enableLocalProxy) resolveLocalProxyPorts() else (10808 to 10809)
            if (settings.enableLocalProxy && (localSocks != 10808 || localHttp != 10809)) {
                VpnManager.logVpn("Local proxy fallback ports: SOCKS5 $localSocks, HTTP $localHttp", LogLevel.INFO)
            }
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
                    localSocksPort = localSocks,
                    localHttpPort = localHttp,
                )
            } else if (app.subscanner.android.core.EngineSupport.effectiveEngine(
                    settings.vpnEngine, node.details,
                ) == app.subscanner.android.core.VpnEngine.MIHOMO
            ) {
                if (firefoxPoweredOn) {
                    powerOffFirefoxIfNeeded()
                    if (!generation.isCurrent(gen)) return
                }
                VpnManager.logVpn(
                    "Starting mihomo engine (${node.details.protocol})…",
                    LogLevel.INFO,
                )
                // Shape-only diagnostic (no uuid/pbk values): which TLS
                // path the core will take, so a dial failure log shows
                // whether reality-opts / vcn / pcs were present.
                VpnManager.logVpn(
                    "mihomo node: security=${node.details.security} " +
                        "reality=${node.details.pbk.isNotBlank()} " +
                        "sni=${node.details.sni} " +
                        "vcn=${node.details.vcn.isNotBlank()} " +
                        "pcs=${node.details.pcs.isNotBlank()} " +
                        "fp=${node.details.fp} flow=${node.details.flow}",
                    LogLevel.INFO,
                )
                val socksPort = allocateEphemeralPort()
                val config = if (socksPort > 0) {
                    app.subscanner.android.core.MihomoConfigBuilder.buildConfig(
                        entries = listOf(socksPort to node.details),
                        dnsPreset = settings.dnsPreset,
                        customDohUrl = settings.customDohUrl,
                    )
                } else {
                    null
                }
                if (config == null) {
                    stopVpnLocked(gen, "Unsupported config for mihomo")
                    return
                }
                val core = mihomoCore
                    ?: app.subscanner.android.mihomo.MihomoCoreManager(this, "vpn")
                        .also { mihomoCore = it }
                mihomoLogDeduper.reset()
                core.onLogLine = { line ->
                    val msg = app.subscanner.android.mihomo.MihomoLogParser.messageOf(line)
                        ?.let { mihomoLogDeduper.offer(it) }
                    if (!msg.isNullOrBlank()) {
                        VpnManager.logVpn(
                            "mihomo: $msg",
                            if (app.subscanner.android.mihomo.MihomoLogParser.isError(line)) {
                                LogLevel.WARN
                            } else {
                                LogLevel.INFO
                            },
                        )
                    }
                }
                val started = withContext(Dispatchers.IO) {
                    core.start(config, listOf(socksPort))
                }
                if (!generation.isCurrent(gen)) {
                    core.stop()
                    return
                }
                if (!started) {
                    stopVpnLocked(
                        gen,
                        core.lastError.ifBlank { "mihomo engine failed to start" },
                    )
                    return
                }
                mihomoRunning = true
                bridgeConfigJson = XrayConfigBuilder.buildSocksBridgeVpnConfig(
                    socksHost = "127.0.0.1",
                    socksPort = socksPort,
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
                    localSocksPort = localSocks,
                    localHttpPort = localHttp,
                )
            } else if (firefoxPoweredOn) {
                powerOffFirefoxIfNeeded()
                if (!generation.isCurrent(gen)) return
            }

            // Dual-stack IPv4 + IPv6 TUN + DNS so neither IPv6 traffic nor IPv6 DNS can leak outside the VPN
            val builder = Builder()
                .setSession("ArminNg VPN")
                .setMtu(safeMtu)
                .addAddress("10.0.85.1", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(settings.dnsPreset.ip)
                .addDnsServer(if (settings.dnsPreset.ip == "1.1.1.1") "8.8.8.8" else "1.1.1.1")

            runCatching {
                builder.addAddress("fd00:85::1", 128)
                builder.addRoute("::", 0)
                builder.addDnsServer(settings.dnsPreset.ipv6)
                builder.addDnsServer(
                    if (settings.dnsPreset.ipv6 == "2606:4700:4700::1111") "2001:4860:4860::8888" else "2606:4700:4700::1111",
                )
            }

            if (settings.splitTunnelMode == app.subscanner.android.core.SplitTunnelMode.ALLOW_ONLY) {
                var added = 0
                for (pkg in settings.splitTunnelPackages) {
                    if (pkg.isNotBlank() && pkg != packageName) {
                        runCatching { builder.addAllowedApplication(pkg) }
                            .onSuccess { added++ }
                    }
                }
                if (SplitTunnelPolicy.shouldAbortAllowOnly(added)) {
                    stopVpnLocked(
                        gen,
                        "Split tunnel (allow only): none of the selected apps could be allowed — pick at least one installed app",
                    )
                    return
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

            if (!generation.isCurrent(gen)) return
            val oldFd = vpnInterface
            val pfd = builder.establish() ?: run {
                stopVpnLocked(gen, "VPN permission revoked or TUN unavailable")
                return
            }
            vpnInterface = pfd
            runCatching { oldFd?.close() }

            if (!generation.isCurrent(gen)) return
            if (!startXrayOnCurrentTun(effectiveNode, bridgeConfigJson, localSocks, localHttp)) {
                stopVpnLocked(gen, error = "")
                return
            }

            // Honest state: stay CONNECTING until the first real probe through the tunnel succeeds.
            updateNotification(effectiveNode, 0, 0L, 0L, connecting = true)
            val readyMs = awaitTunnelReady(gen)
            if (!generation.isCurrent(gen)) return
            if (readyMs == null) {
                VpnManager.logVpn("Tunnel did not become ready in time", LogLevel.ERR)
                // Surface the core's real dial failure when mihomo gave
                // one (e.g. an x509 name mismatch) instead of only the
                // generic message.
                val dialErr = if (mihomoRunning) mihomoCore?.lastDialError.orEmpty() else ""
                // A REALITY node failing with an x509 name mismatch was
                // forwarded to its dest site: the server did not accept
                // this link's pbk/sid/SNI (stale or rotated config).
                // Say so plainly instead of leaving a raw cert error
                // that looks like an engine bug.
                val realityRejected = mihomoRunning &&
                    effectiveNode.details.pbk.isNotBlank() &&
                    dialErr.contains("x509", ignoreCase = true)
                stopVpnLocked(
                    gen,
                    when {
                        realityRejected ->
                            "Server rejected this REALITY config (pbk/sid/SNI) — " +
                                "it may be stale; rescan or pick another config. " +
                                "mihomo: ${dialErr.take(120)}"
                        dialErr.isNotBlank() ->
                            "Tunnel did not become ready — mihomo: ${dialErr.take(160)}"
                        else ->
                            "Tunnel did not become ready — try again or pick another config"
                    },
                )
                return
            }

            activeNode = effectiveNode
            connectingNode = null
            consecutiveHealthFails = 0
            activeEngine = app.subscanner.android.core.EngineSupport.effectiveEngine(
                settings.vpnEngine, effectiveNode.details,
            )
            val now = System.currentTimeMillis()
            VpnManager.updateState {
                it.copy(
                    status = VpnStatus.CONNECTED,
                    activeEngine = activeEngine,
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
                if (activeEngine == app.subscanner.android.core.VpnEngine.MIHOMO) add("MIHOMO")
                add(settings.routingMode.name)
                add(settings.dnsPreset.label)
                add("MTU:$safeMtu")
                add("IPv4+v6")
                if (settings.blockQuic) add("noQUIC")
                if (settings.tlsFragment && effectiveNode.details.protocol != "firefox") add("Frag")
                if (settings.enableLocalProxy) add("SOCKS:$localSocks/HTTP:$localHttp")
            }.joinToString("/")
            VpnManager.logVpn("VPN connected ($flags) -> ${effectiveNode.countryCode} ${effectiveNode.exitIp}", LogLevel.OK)
            updateNotification(effectiveNode, readyMs.toInt(), 0L, 0L)
            startMonitorLoop()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (generation.isCurrent(gen)) {
                val msg = e.message ?: e.javaClass.simpleName
                VpnManager.logVpn("VPN start failed: $msg", LogLevel.ERR)
                stopVpnLocked(gen, msg)
            }
        }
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
            speedTestPort = VpnManager.speedTestEndpoint.port,
            speedTestUser = VpnManager.speedTestEndpoint.username,
            speedTestPass = VpnManager.speedTestEndpoint.password,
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

    private suspend fun switchCoreNodeLocked(gen: Int, next: VerifiedNode, isFailover: Boolean) {
        if (!generation.isCurrent(gen)) return
        if (isFailover && !ScanManager.state.value.settings.autoFailover) {
            VpnManager.logVpn("Auto-switch is off in Settings — staying on the chosen config", LogLevel.INFO)
            return
        }
        val settingsNow = ScanManager.state.value.settings
        val nextEngine = app.subscanner.android.core.EngineSupport.effectiveEngine(
            settingsNow.vpnEngine, next.details,
        )
        val firefoxInvolved = next.details.protocol == "firefox" ||
            activeNode?.details?.protocol == "firefox" ||
            connectingNode?.details?.protocol == "firefox"
        // The fast path only restarts the Xray controller on the existing
        // TUN; any engine change (or a mihomo node on either side) needs
        // the full establish so the daemon lifecycle stays correct.
        val engineChange = nextEngine != activeEngine ||
            nextEngine == app.subscanner.android.core.VpnEngine.MIHOMO
        if (firefoxInvolved || engineChange || vpnInterface == null) {
            establishAndStartLocked(gen, next)
            return
        }
        speedTestJob?.cancel()
        speedTestJob = null
        connectingNode = next
        if (firefoxPoweredOn) {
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
        val settings = ScanManager.state.value.settings
        val (localSocks, localHttp) = if (settings.enableLocalProxy) resolveLocalProxyPorts() else (10808 to 10809)
        if (startXrayOnCurrentTun(next, null, localSocks, localHttp)) {
            val readyMs = awaitTunnelReady(gen)
            if (!generation.isCurrent(gen)) return
            if (readyMs == null) {
                VpnManager.logVpn("Switched tunnel did not become ready in time", LogLevel.ERR)
                stopVpnLocked(gen, "Tunnel did not become ready — try again or pick another config")
                return
            }
            activeNode = next
            connectingNode = null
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
            stopVpnLocked(gen, error = "")
        }
    }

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
                                    val fallback = VpnManager.pickBestCandidate(
                                        excludeKeys = FailoverExclusions.forFailover(failedKeys, currentKey),
                                    )
                                    if (fallback != null) {
                                        submitLifecycle { gen ->
                                            switchCoreNodeLocked(gen, fallback, isFailover = true)
                                        }
                                    } else {
                                        consecutiveHealthFails = 0
                                        failedKeys.clear()
                                        VpnManager.updateState { it.copy(pingMs = 0) }
                                        VpnManager.logVpn("Auto-switch: no alternate config available — staying on the chosen config", LogLevel.WARN)
                                        requestTileRefresh()
                                    }
                                }
                                !failoverEnabled -> {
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

    private fun stopMihomo() {
        if (mihomoRunning) {
            mihomoRunning = false
            runCatching { mihomoCore?.stop() }
        }
    }

    private fun closeTun() {
        val pfd = vpnInterface
        vpnInterface = null
        runCatching { pfd?.close() }
    }

    private suspend fun powerOffFirefoxIfNeeded() {
        if (!firefoxPoweredOn) return
        firefoxPoweredOn = false
        withContext(NonCancellable) {
            runCatching { app.subscanner.android.firefox.FirefoxCoreManager.setPower(false) }
        }
    }

    private suspend fun stopVpnLocked(gen: Int, error: String? = null) {
        if (!generation.isCurrent(gen)) return
        speedTestJob?.cancel()
        speedTestJob = null
        monitorJob?.cancel()
        monitorJob = null
        stopCore()
        stopMihomo()
        activeEngine = null
        closeTun()
        activeNode = null
        connectingNode = null
        consecutiveHealthFails = 0
        powerOffFirefoxIfNeeded()
        if (!generation.isCurrent(gen)) return
        when {
            error == null -> {
                VpnManager.resetDisconnected()
                VpnManager.logVpn("VPN disconnected", LogLevel.INFO)
            }
            error.isNotEmpty() -> VpnManager.resetDisconnected(error)
            else -> Unit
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
            firefoxPoweredOn = false
            app.subscanner.android.firefox.FirefoxCoreManager.powerOffInBackground()
        }
        speedTestJob?.cancel()
        monitorJob?.cancel()
        stopCore()
        stopMihomo()
        activeEngine = null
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

    private fun updateNotification(node: VerifiedNode?, pingMs: Int, rxBps: Long, txBps: Long, connecting: Boolean = false) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(node, pingMs, rxBps, txBps, connecting))
    }

    private fun buildNotification(node: VerifiedNode?, pingMs: Int, rxBps: Long, txBps: Long, connecting: Boolean = false): Notification {
        val isFa = ScanManager.state.value.settings.language == AppLanguage.FA
        val nextLabel = if (isFa) "نود بعدی" else "Next"
        val disconnectLabel = if (isFa) "قطع اتصال" else "Disconnect"
        val connectingLabel = if (isFa) "در حال اتصال…" else "Connecting…"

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
            "ArminNg · $connectingLabel"
        }
        val speedText = if (connecting || node == null) {
            connectingLabel
        } else {
            "↓ ${formatRate(rxBps)}  ↑ ${formatRate(txBps)}"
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