package app.subscanner.android.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
                // Verify all batch SOCKS ports are accepting connections before blasting probes
                val allReady = waitForAllPorts(
                    ports = activeEntries.map { it.first },
                    maxWaitMs = 2600L,
                    isCancelled = isCancelled,
                )
                if (!allReady || isCancelled()) {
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
                                        onError = { err -> firstProbeErr.compareAndSet(null, err) },
                                    )
                                    if (geo != null) {
                                        val verified = VerifiedNode(
                                            rawConfig = node.rawConfig,
                                            details = node.details,
                                            pingMs = geo.pingMs,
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
            withContext(Dispatchers.IO) {
                runCatching {
                    if (controller.isRunning) controller.stopLoop()
                }
            }
        }

        if (startFailed && activeEntries.size > 1 && !isCancelled()) {
            val activeNodes = activeEntries.map { it.second }
            val mid = activeNodes.size / 2
            val left = testBatch(activeNodes.subList(0, mid), timeoutSec, allowInsecure, isCancelled, onDiagnostic, errorBudget, onNodeVerified, onNodeDone)
            val right = testBatch(activeNodes.subList(mid, activeNodes.size), timeoutSec, allowInsecure, isCancelled, onDiagnostic, errorBudget, onNodeVerified, onNodeDone)
            return left + right
        }
        return result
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

    private suspend fun waitForAllPorts(ports: List<Int>, maxWaitMs: Long, isCancelled: () -> Boolean): Boolean =
        coroutineScope {
            if (ports.isEmpty()) return@coroutineScope false
            // First wait for port #0 so Xray finishes initializing before checking the rest
            if (!waitForPort(ports.first(), maxWaitMs, isCancelled)) return@coroutineScope false
            if (ports.size == 1) return@coroutineScope true
            ports.drop(1).map { port ->
                async(Dispatchers.IO) {
                    waitForPort(port, maxWaitMs = 900L, isCancelled = isCancelled)
                }
            }.awaitAll().all { it }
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