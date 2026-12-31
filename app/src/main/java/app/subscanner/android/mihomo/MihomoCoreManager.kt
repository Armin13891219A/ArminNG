package app.subscanner.android.mihomo

import android.content.Context
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Owns one mihomo core process (MetaCubeX/mihomo, GPL-3.0 — same license
 * as ArminNg; binary pinned in tools/fetch_mihomo.sh).
 *
 * The core ships as `libmihomo.so` in jniLibs: with legacy packaging that
 * is the only location Android extracts with the exec bit, and
 * nativeLibraryDir is exec-allowed under targetSdk 35 (app data dirs are
 * not). It runs under the app UID, which the VpnService Builder already
 * excludes from the TUN, so its outbound sockets never loop — the same
 * arrangement the Firefox daemon (libarmancore.so) relies on.
 *
 * Mihomo does NOT own the TUN in this design: it exposes loopback SOCKS
 * listeners and Xray bridges TUN traffic into them, exactly like Firefox.
 * Routing, bypass-Iran, DNS/DoH, split-tunnel, stats, health checks and
 * the speed test therefore keep working unchanged.
 */
class MihomoCoreManager(context: Context, private val instanceName: String) {

    private val appContext = context.applicationContext
    private val workDir: File = File(appContext.filesDir, "mihomo_$instanceName")

    @Volatile
    private var process: Process? = null

    @Volatile
    var lastError: String = ""
        private set

    /**
     * Receives every core output line as it arrives (wired to the app
     * log by the VPN service / scanner diagnostics). 1.3.7 swallowed
     * core output, so a fatal startup line never reached the in-app log.
     */
    @Volatile
    var onLogLine: ((String) -> Unit)? = null

    /** Last real dial failure reported by the core, "" when none yet. */
    @Volatile
    var lastDialError: String = ""
        private set

    private val logTail = ArrayDeque<String>()
    private var logThread: Thread? = null

    val isRunning: Boolean get() = process?.isAlive == true

    fun binaryFile(): File = File(appContext.applicationInfo.nativeLibraryDir, "libmihomo.so")

    /**
     * Starts the core with [configJson] and waits until every port in
     * [socksPorts] accepts a loopback connection. Returns false (with
     * [lastError] set from the core's own output) on any failure; the
     * process is always cleaned up in that case.
     */
    fun start(configJson: String, socksPorts: List<Int>, timeoutMs: Long = 8_000L): Boolean {
        stop()
        lastError = ""
        lastDialError = ""
        val binary = binaryFile()
        if (!binary.exists()) {
            lastError = "mihomo core missing from this build (libmihomo.so)"
            return false
        }
        return try {
            workDir.mkdirs()
            val configFile = File(workDir, "config.json")
            configFile.writeText(configJson, Charsets.UTF_8)
            val pb = ProcessBuilder(
                binary.absolutePath,
                "-d", workDir.absolutePath,
                "-f", configFile.absolutePath,
            )
            pb.directory(workDir)
            pb.environment()["HOME"] = workDir.absolutePath
            pb.environment()["TMPDIR"] = workDir.absolutePath
            pb.redirectErrorStream(true)
            val proc = pb.start()
            process = proc
            startLogDrain(proc)
            val deadline = System.currentTimeMillis() + timeoutMs
            var ready = false
            while (System.currentTimeMillis() < deadline) {
                if (!proc.isAlive) break
                if (socksPorts.all { portOpen(it) }) {
                    ready = true
                    break
                }
                Thread.sleep(40L)
            }
            if (!ready) {
                // Give the drain thread a moment to deliver the fatal
                // line before reading the tail — the process can die
                // faster than its last output is consumed.
                if (!proc.isAlive) runCatching { logThread?.join(400L) }
                val tail = synchronized(logTail) { logTail.toList() }
                val coreMsg = MihomoLogParser.errorFrom(tail.takeLast(10))
                lastError = when {
                    !proc.isAlive -> "mihomo exited early" +
                        if (!coreMsg.isNullOrBlank()) ": ${coreMsg.take(180)}" else ""
                    else -> "mihomo SOCKS listener did not open in time" +
                        if (!coreMsg.isNullOrBlank()) ": ${coreMsg.take(180)}" else ""
                }
                stop()
                false
            } else {
                true
            }
        } catch (e: Exception) {
            lastError = "mihomo start failed: ${(e.message ?: e.javaClass.simpleName).take(180)}"
            stop()
            false
        }
    }

    fun stop() {
        val proc = process
        process = null
        if (proc != null) {
            runCatching { proc.destroy() }
            runCatching {
                if (!proc.waitFor(600L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        }
        logThread?.interrupt()
        logThread = null
    }

    /** Core version string from `libmihomo.so -v`, or "" when unavailable. */
    fun version(): String {
        val binary = binaryFile()
        if (!binary.exists()) return ""
        return runCatching {
            val proc = ProcessBuilder(binary.absolutePath, "-v")
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor(3L, java.util.concurrent.TimeUnit.SECONDS)
            out.lineSequence().firstOrNull()?.trim().orEmpty()
        }.getOrDefault("")
    }

    private fun portOpen(port: Int): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 150)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun startLogDrain(proc: Process) {
        val t = Thread {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(logTail) {
                        logTail.addLast(line)
                        while (logTail.size > 40) logTail.removeFirst()
                    }
                    MihomoLogParser.dialErrorOf(line)?.let { lastDialError = it }
                    runCatching { onLogLine?.invoke(line) }
                }
            }
        }
        t.isDaemon = true
        t.name = "mihomo-log-$instanceName"
        t.start()
        logThread = t
    }
}
