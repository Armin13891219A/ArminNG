package app.subscanner.android.freeengine

import android.content.Context
import app.subscanner.android.core.FreeEngineMode
import app.subscanner.android.core.FreeEngines
import app.subscanner.android.core.TorBridgeFetcher
import app.subscanner.android.core.TorTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns the standalone Aether process behind the free engines
 * (WARP / Psiphon / Tor). The binary is the official Aether release
 * already packaged as `libaether.so` for the Firefox core's WARP
 * fallback (AGPL-3.0, binary only — no Aether code in this app).
 *
 * Lifecycle mirrors FirefoxCoreManager: start process -> wait for the
 * local SOCKS5 listener -> VPN service bridges SOCKS into the TUN.
 * The listener being up does not mean the tunnel carries traffic;
 * the VPN service's through-tunnel probe stays the honesty gate.
 */
object AetherEngineManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stdinKeepAlive: java.io.OutputStream? = null

    @Volatile
    var activeMode: FreeEngineMode? = null
        private set

    private val lastLogLine = AtomicReference("")

    /** Most recent cleaned engine log line, for honest error messages. */
    fun lastLogLine(): String = lastLogLine.get()

    private fun isAlive(): Boolean {
        val p = process ?: return false
        return try {
            p.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }
    }

    private fun dataDir(context: Context, mode: FreeEngineMode): File =
        File(context.filesDir, "aether-${mode.protocol}").apply { mkdirs() }

    /**
     * Starts [mode] and waits until its SOCKS5 listener accepts.
     * Returns null on success, or a user-facing error message.
     */
    suspend fun start(
        context: Context,
        mode: FreeEngineMode,
        torTransport: TorTransport = TorTransport.AUTO,
        torCustomBridges: String = "",
        psiphonRegion: String = "",
        onLog: (String) -> Unit = {},
    ): String? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        stop()
        val nativeDir = File(appCtx.applicationInfo.nativeLibraryDir)
        val bin = File(nativeDir, "libaether.so")
        if (!bin.exists()) {
            return@withContext "WARP engine (libaether.so) missing in this build"
        }
        // Helper binaries from the official Aether archive (pt/),
        // packaged as native libs so Android extracts them executable.
        val psiphonBin = File(nativeDir, "libpsiphon.so").takeIf { it.exists() }
        val lyrebirdBin = File(nativeDir, "liblyrebird.so").takeIf { it.exists() }
        if (mode == FreeEngineMode.PSIPHON && psiphonBin == null) {
            onLog("Psiphon helper (libpsiphon.so) not packaged; engine may fail to start")
        }
        if (mode == FreeEngineMode.TOR && lyrebirdBin == null) {
            onLog("Tor transport helper (liblyrebird.so) not packaged; bridges may be unavailable")
        }

        val dir = dataDir(appCtx, mode)
        var bridgeFile: File? = null
        if (mode == FreeEngineMode.TOR && torTransport != TorTransport.DIRECT) {
            val manual = FreeEngines.parseBridgeLines(torCustomBridges)
            val fetched = if (manual.isEmpty()) {
                onLog("Fetching Tor bridges from torproject.org…")
                TorBridgeFetcher.fetch(dir).also {
                    onLog(
                        if (it.lines.isEmpty()) {
                            "Bridge fetch returned nothing; engine will try its own discovery"
                        } else {
                            "Got ${it.lines.size} Tor bridges${if (it.fromCache) " (cache)" else ""}"
                        },
                    )
                }.lines
            } else {
                manual
            }
            val selected = FreeEngines.selectBridges(fetched, torTransport)
            if (selected.isNotEmpty()) {
                bridgeFile = File(dir, "bridges.txt").apply {
                    writeText(FreeEngines.bridgeFileContent(selected), Charsets.UTF_8)
                }
                onLog("Using ${selected.size} Tor bridges (${torTransport.name.lowercase()})")
            }
        }

        File(dir, "tmp").mkdirs()
        val args = FreeEngines.commandArgs(
            mode = mode,
            bridgeFilePath = bridgeFile?.absolutePath,
            psiphonRegion = psiphonRegion,
            psiphonBinPath = psiphonBin?.absolutePath,
            lyrebirdBinPath = lyrebirdBin?.absolutePath,
            torBridgesImmediately = mode == FreeEngineMode.TOR &&
                torTransport != TorTransport.DIRECT && bridgeFile == null,
        )
        val pb = ProcessBuilder(listOf(bin.absolutePath) + args)
        pb.directory(dir)
        val env = pb.environment()
        env.putAll(
            FreeEngines.environment(
                mode = mode,
                homeDir = dir.absolutePath,
                psiphonBinPath = psiphonBin?.absolutePath,
                lyrebirdBinPath = lyrebirdBin?.absolutePath,
            ),
        )
        val tz = TimeZone.getDefault()
        env["TZ"] = tz.id
        val apexDir = File("/apex/com.android.conscrypt/cacerts")
        val sysDir = if (apexDir.exists()) apexDir.absolutePath else "/system/etc/security/cacerts"
        env["SSL_CERT_DIR"] = "$sysDir:/data/misc/keychain/certs-added"

        lastLogLine.set("")
        val started = runCatching { pb.start() }.getOrElse { e ->
            return@withContext e.message ?: "Aether engine start failed"
        }
        process = started
        stdinKeepAlive = started.outputStream
        activeMode = mode
        // Forward engine logs to the app log so a failed connect is
        // diagnosable on-device instead of a bare timeout.
        fun drain(stream: java.io.InputStream) {
            scope.launch {
                runCatching {
                    stream.bufferedReader().forEachLine { raw ->
                        val line = FreeEngines.cleanLogLine(raw)
                        if (line.isNotBlank()) {
                            lastLogLine.set(line)
                            onLog(line)
                        }
                    }
                }
            }
        }
        drain(started.errorStream)
        drain(started.inputStream)

        // Aether exposes its SOCKS listener only after the tunnel's
        // data plane validates (first WARP registration/scan, Psiphon
        // tunnel setup and Tor bootstrap all happen before the bind),
        // so the wait must cover the mode's full ready budget — or an
        // early exit with a useful last log line.
        val deadline = System.currentTimeMillis() + FreeEngines.readyTimeoutMs(mode)
        while (System.currentTimeMillis() < deadline) {
            if (!isAlive()) {
                val why = lastLogLine.get().ifBlank { "engine exited during startup" }
                stop()
                return@withContext "${mode.protocol} engine failed: $why"
            }
            if (canConnect(mode.socksPort)) return@withContext null
            delay(300L)
        }
        val why = lastLogLine.get()
        stop()
        if (why.isBlank()) {
            "${mode.protocol} engine SOCKS listener timeout"
        } else {
            "${mode.protocol} engine timeout: $why"
        }
    }

    private fun canConnect(port: Int): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(FreeEngines.SOCKS_HOST, port), 400)
            true
        }
    }.getOrDefault(false)

    fun stop() {
        val p = process
        process = null
        activeMode = null
        runCatching { stdinKeepAlive?.close() }
        stdinKeepAlive = null
        if (p != null) {
            runCatching { p.destroy() }
            scope.launch {
                delay(800L)
                runCatching {
                    p.exitValue()
                }.onFailure {
                    // Still running after SIGTERM grace period.
                    runCatching { p.destroyForcibly() }
                }
            }
        }
    }
}
