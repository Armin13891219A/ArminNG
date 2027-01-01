package app.subscanner.android.core

import android.content.Context
import app.subscanner.android.mihomo.MihomoCoreManager
import app.subscanner.android.mihomo.MihomoLogParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Scanner engine for nodes that run on mihomo. Mirrors [XrayEngine]:
 * one core process per batch, one loopback SOCKS listener per candidate
 * pinned to that candidate's proxy, then the same real through-tunnel
 * [GeoProbe] — a node is verified only on an actual exit-IP success,
 * never on the core merely starting.
 */
class MihomoEngine(context: Context, instanceName: String = "scan") {

    private val core = MihomoCoreManager(context, instanceName)

    @Volatile
    private var activeCore: MihomoCoreManager? = null

    fun getVersion(): String = core.version()

    fun stopActive() {
        activeCore?.stop()
        activeCore = null
        core.stop()
    }

    suspend fun testBatch(
        candidates: List<ParsedNode>,
        timeoutSec: Int,
        isCancelled: () -> Boolean,
        onDiagnostic: ((String, LogLevel) -> Unit)? = null,
        errorBudget: java.util.concurrent.atomic.AtomicInteger? = null,
        onNodeVerified: ((VerifiedNode) -> Unit)? = null,
        onNodeDone: (() -> Unit)? = null,
        delayMode: DelayTestMode = DelayTestMode.WARM,
        delayType: DelayTestType = DelayTestType.HTTPS,
    ): List<VerifiedNode> {
        if (candidates.isEmpty() || isCancelled()) return emptyList()
        val usable = candidates.filter { MihomoConfigBuilder.buildProxy(it.details, "chk") != null }
        val skipped = candidates.size - usable.size
        if (skipped > 0) {
            repeat(skipped) { onNodeDone?.invoke() }
            if (onDiagnostic != null && (errorBudget == null || errorBudget.getAndDecrement() > 0)) {
                onDiagnostic("mihomo skipped $skipped unsupported node(s)", LogLevel.WARN)
            }
        }
        if (usable.isEmpty()) return emptyList()

        val ports = findFreePorts(usable.size)
        if (ports.size != usable.size) {
            repeat(usable.size) { onNodeDone?.invoke() }
            return emptyList()
        }
        val config = MihomoConfigBuilder.buildConfig(ports.zip(usable.map { it.details }))
        if (config == null) {
            repeat(usable.size) { onNodeDone?.invoke() }
            return emptyList()
        }

        // Forward the core's own error/warning lines to scanner
        // diagnostics (budget-capped) so a fatal startup line is
        // visible instead of a bare "core start failed".
        val logDeduper = app.subscanner.android.mihomo.MihomoLogDeduper()
        core.onLogLine = { line ->
            val level = MihomoLogParser.levelOf(line)
            if (level == "fatal" || level == "error" || level == "warning" || level == "warn") {
                val msg = MihomoLogParser.messageOf(line)?.let { logDeduper.offer(it) }
                if (!msg.isNullOrBlank() && onDiagnostic != null &&
                    (errorBudget == null || errorBudget.getAndDecrement() > 0)
                ) {
                    onDiagnostic("mihomo: $msg", LogLevel.WARN)
                }
            }
        }
        var startFailed = false
        val result: List<VerifiedNode> = try {
            val started = withContext(Dispatchers.IO) {
                if (isCancelled()) return@withContext false
                activeCore = core
                core.start(config, ports)
            }
            if (!started || isCancelled()) {
                startFailed = !isCancelled()
                if (startFailed && usable.size == 1 && onDiagnostic != null) {
                    if (errorBudget == null || errorBudget.getAndDecrement() > 0) {
                        onDiagnostic(
                            "mihomo skipped ${usable.first().details.protocol} node: " +
                                core.lastError.ifBlank { "core start failed" },
                            LogLevel.WARN,
                        )
                    }
                }
                repeat(usable.size) { onNodeDone?.invoke() }
                emptyList()
            } else {
                val probeTimeoutMs = timeoutSec.coerceIn(2, 12) * 1000
                val firstProbeErr = java.util.concurrent.atomic.AtomicReference<String?>(null)
                val ok = coroutineScope {
                    ports.zip(usable).mapIndexed { idx, (port, node) ->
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
                                    val tcpMs = if (delayType == DelayTestType.TCP &&
                                        !EngineSupport.isUdpNative(node.details)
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
                        onDiagnostic("Sample mihomo probe fail: ${firstProbeErr.get()}", LogLevel.WARN)
                    }
                }
                ok
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (activeCore === core) activeCore = null
            withContext(NonCancellable + Dispatchers.IO) { core.stop() }
        }

        // One bad proxy can make the whole core refuse the config; bisect
        // like XrayEngine so a single broken node never sinks the batch.
        if (startFailed && usable.size > 1 && !isCancelled()) {
            val mid = usable.size / 2
            val left = testBatch(
                usable.subList(0, mid), timeoutSec, isCancelled,
                onDiagnostic, errorBudget, onNodeVerified, null, delayMode, delayType,
            )
            val right = testBatch(
                usable.subList(mid, usable.size), timeoutSec, isCancelled,
                onDiagnostic, errorBudget, onNodeVerified, null, delayMode, delayType,
            )
            return left + right
        }
        return result
    }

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

    private fun findFreePorts(count: Int): List<Int> {
        val sockets = ArrayList<ServerSocket>(count)
        return try {
            val loopback = InetAddress.getByName("127.0.0.1")
            repeat(count) {
                sockets.add(ServerSocket(0, 1, loopback))
            }
            sockets.map { it.localPort }
        } finally {
            sockets.forEach { runCatching { it.close() } }
        }
    }
}
