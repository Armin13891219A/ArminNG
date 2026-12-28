package app.subscanner.android.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class XrayEngine {

    @Volatile
    private var activeController: CoreController? = null

    @Volatile
    private var initialized = false

    private val lock = Any()

    fun init(envDir: String) {
        if (initialized) return
        synchronized(lock) {
            if (!initialized) {
                runCatching { Libv2ray.initCoreEnv(envDir, "") }
                initialized = true
            }
        }
    }

    fun getVersion(): String = runCatching {
        Libv2ray.checkVersionX().trim()
    }.getOrDefault("Xray-core")

    fun stopActive() {
        synchronized(lock) {
            val ctrl = activeController
            activeController = null
            if (ctrl != null) {
                runCatching {
                    if (ctrl.isRunning) ctrl.stopLoop()
                }
            }
        }
    }

    suspend fun testBatch(
        candidates: List<ParsedNode>,
        timeoutSec: Int,
        allowInsecure: Boolean,
        isCancelled: () -> Boolean,
        onDiagnostic: ((String, LogLevel) -> Unit)? = null,
        errorBudget: java.util.concurrent.atomic.AtomicInteger? = null,
        onNodeVerified: ((VerifiedNode) -> Unit)? = null,
        onNodeDone: (() -> Unit)? = null,
        delayMode: DelayTestMode = DelayTestMode.WARM,
        delayType: DelayTestType = DelayTestType.HTTPS,
    ): List<VerifiedNode> {
        if (candidates.isEmpty() || isCancelled()) return emptyList()

        val ports = findFreePorts(candidates.size)
        if (ports.size != candidates.size) return emptyList()
        val built = XrayConfigBuilder.buildBatch(ports.zip(candidates), allowInsecure) ?: return emptyList()
        val activeEntries = built.entries

        var startFailed = false
        var startError: String? = null
        val controller = createController()

        val result: List<VerifiedNode> = try {
            val started = withContext(Dispatchers.IO) {
                synchronized(lock) {
                    if (isCancelled()) return@withContext false
                    activeController = controller
                }
                try {
                    controller.startLoop(built.json, -1)
                    true
                } catch (e: Exception) {
                    startError = (e.message ?: e.javaClass.simpleName).take(220)
                    false
                }
            }

            if (!started || isCancelled()) {
                startFailed = !isCancelled()
                if (startFailed && activeEntries.size == 1 && onDiagnostic != null) {
                    if (errorBudget == null || errorBudget.getAndDecrement() > 0) {
                        val proto = activeEntries.first().second.details.protocol
                        onDiagnostic("Xray skipped $proto node: ${startError ?: "startLoop failed"}", LogLevel.WARN)
                    }
                }
                emptyList()
            } else {
                val portReady = waitForPort(activeEntries.first().first, maxWaitMs = 2000L, isCancelled = isCancelled)
                // A listening SOCKS port is not proof the core survived
                // startup: it can die right after binding (bad outbound,
                // geo data) and every probe then fails opaquely. Require
                // the core to still report running before probing.
                val ready = portReady && runCatching { controller.isRunning }.getOrDefault(false)
                if (!ready || isCancelled()) {
                    startFailed = !isCancelled()
                    if (startFailed && activeEntries.size == 1 && onDiagnostic != null) {
                        if (errorBudget == null || errorBudget.getAndDecrement() > 0) {
                            onDiagnostic("Xray local SOCKS port did not open", LogLevel.WARN)
                        }
                    }
                    emptyList()
                } else {
                    val probeTimeoutMs = (timeoutSec.coerceIn(2, 12) * 1000)
                    val firstProbeErr = java.util.concurrent.atomic.AtomicReference<String?>(null)
                    val ok = coroutineScope {
                        activeEntries.mapIndexed { idx, (port, node) ->
                            async(Dispatchers.IO) {
                                try {
                                    if (isCancelled()) return@async null
                                    val geo = GeoProbe.probeViaSocks5(
                                        socksPort = port,
                                        timeoutMs = probeTimeoutMs,
                                        startIndex = idx,
                                        delayMode = delayMode,
                                        onError = { err -> firstProbeErr.compareAndSet(null, err) },
                                    )
                                    if (geo != null) {
                                        // TCP delay type: exit IP/country are
                                        // still verified through the tunnel
                                        // above; only the reported delay is
                                        // the direct TCP connect time to the
                                        // node. Hysteria2 is UDP, so it keeps
                                        // the HTTPS delay, and a failed TCP
                                        // connect never un-verifies a node
                                        // whose tunnel just worked.
                                        val tcpMs = if (delayType == DelayTestType.TCP &&
                                            node.details.protocol != "hysteria2"
                                        ) {
                                            tcpConnectMs(
                                                node.details.host,
                                                node.details.port,
                                                timeoutMs = minOf(probeTimeoutMs, 3000),
                                            )
                                        } else {
                                            null
                                        }
                                        val verified = VerifiedNode(
                                            rawConfig = node.rawConfig,
                                            details = node.details,
                                            pingMs = tcpMs ?: geo.pingMs,
                                            rankMs = tcpMs ?: geo.bestSampleMs,
                                            exitIp = geo.exitIp,
                                            country = geo.country,
                                            countryCode = geo.countryCode,
                                        )
                                        onNodeVerified?.invoke(verified)
                                        verified
                                    } else {
                                        null
                                    }
                                } finally {
                                    onNodeDone?.invoke()
                                }
                            }
                        }.awaitAll().filterNotNull()
                    }
                    if (ok.isEmpty() && onDiagnostic != null && firstProbeErr.get() != null) {
                        if (errorBudget == null || errorBudget.getAndDecrement() > 0) {
                            onDiagnostic("Sample probe fail: ${firstProbeErr.get()}", LogLevel.WARN)
                        }
                    }
                    ok
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            synchronized(lock) {
                if (activeController === controller) {
                    activeController = null
                }
            }
            // NonCancellable: when the batch job is cancelled, a plain
            // withContext here throws immediately and the core keeps
            // running orphaned, holding its SOCKS ports and the TUN-less
            // outbound sockets. Stopping must always run to completion.
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    if (controller.isRunning) controller.stopLoop()
                }
            }
        }

        if (startFailed && activeEntries.size > 1 && !isCancelled()) {
            val activeNodes = activeEntries.map { it.second }
            val mid = activeNodes.size / 2
            val left = testBatch(activeNodes.subList(0, mid), timeoutSec, allowInsecure, isCancelled, onDiagnostic, errorBudget, onNodeVerified, onNodeDone, delayMode, delayType)
            val right = testBatch(activeNodes.subList(mid, activeNodes.size), timeoutSec, allowInsecure, isCancelled, onDiagnostic, errorBudget, onNodeVerified, onNodeDone, delayMode, delayType)
            return left + right
        }
        return result
    }

    /**
     * Direct TCP handshake time (SYN -> SYN/ACK) to the node, DNS included
     * in the measurement start only after resolution so the number stays a
     * connect time. Rounded to nearest ms; null on any failure.
     */
    private fun tcpConnectMs(host: String, port: Int, timeoutMs: Int): Int? {
        val cleanHost = host.trim().trim('[', ']')
        if (cleanHost.isEmpty() || port !in 1..65535) return null
        val address = runCatching { InetAddress.getByName(cleanHost) }.getOrNull() ?: return null
        val startNs = System.nanoTime()
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(address, port), timeoutMs.coerceIn(300, 5000))
            }
            val elapsedNs = (System.nanoTime() - startNs).coerceAtLeast(0L)
            ((elapsedNs + 500_000L) / 1_000_000L).toInt().coerceAtLeast(1)
        } catch (_: Exception) {
            null
        }
    }

    private fun createController(): CoreController {
        val handler = object : CoreCallbackHandler {
            override fun onEmitStatus(p0: Long, p1: String?): Long = 0L
            override fun shutdown(): Long = 0L
            override fun startup(): Long = 0L
        }
        return Libv2ray.newCoreController(handler)
    }

    private fun findFreePorts(count: Int): List<Int> {
        val sockets = ArrayList<ServerSocket>(count)
        return try {
            val loopback = InetAddress.getByName("127.0.0.1")
            repeat(count) {
                val ss = ServerSocket(0, 1, loopback)
                sockets.add(ss)
            }
            sockets.map { it.localPort }
        } finally {
            sockets.forEach { runCatching { it.close() } }
        }
    }

    private suspend fun waitForPort(port: Int, maxWaitMs: Long, isCancelled: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + maxWaitMs
            while (System.currentTimeMillis() < deadline && !isCancelled()) {
                val ok = try {
                    Socket().use { s ->
                        s.connect(InetSocketAddress("127.0.0.1", port), 120)
                    }
                    true
                } catch (_: Exception) {
                    false
                }
                if (ok) return@withContext true
                delay(20)
            }
            false
        }
}
