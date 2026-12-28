package app.subscanner.android.firefox

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.net.Proxy
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class FirefoxAccount(
    val id: String,
    val email: String,
    val name: String,
    val enabled: Boolean,
    val active: Boolean,
    val status: String,
    val reason: String,
    val usedBytes: Long,
    val limitBytes: Long,
    val remainingBytes: Long,
    val usedPercent: Double,
    val unlimited: Boolean,
    val reasonCode: String = "",
    val usageCheckedAt: String = "",
)

data class FirefoxLocation(
    val code: String,
    val name: String,
    val city: String,
    val recommended: Boolean,
    val pingMs: Long,
    val pingError: String,
)

data class FirefoxSignInState(
    val id: String,
    val email: String,
    val step: String, // working, need_email_code, need_totp, need_unblock_code, need_captcha, need_email_link, done, failed, cancelled
    val message: String,
    val error: String,
    val captcha: String,
    val accountId: String,
) {
    val isFinished: Boolean get() = step in setOf("done", "failed", "cancelled")
    val needsInput: Boolean get() = step.startsWith("need_")
}

data class FirefoxPingSummary(
    val answered: Int,
    val total: Int,
    val fastestName: String = "",
    val fastestMs: Long = 0L,
)

data class FirefoxUiState(
    val coreRunning: Boolean = false,
    val coreReady: Boolean = false,
    val coreError: String = "",
    val phase: String = "off",
    val phaseMessage: String = "",
    val selection: String = "", // "", "fastest", or country code
    val selectionName: String = "",
    val proxyListen: String = "",
    val accounts: List<FirefoxAccount> = emptyList(),
    val locations: List<FirefoxLocation> = emptyList(),
    val isPinging: Boolean = false,
    val exitIp: String = "",
    val exitCountryCode: String = "",
) {
    val activeAccount: FirefoxAccount?
        get() = accounts.firstOrNull { it.active } ?: accounts.firstOrNull { it.enabled } ?: accounts.firstOrNull()
    val hasAccount: Boolean get() = accounts.isNotEmpty()
}

/**
 * Manages the bundled GPL-3.0 `libarmancore.so` daemon (from armanlife/arman-vpn-client)
 * running as an isolated native process in `-app` mode, communicating solely over loopback
 * HTTP (`127.0.0.1:10820`) protected by `local-api.token` (`X-Local-Token`).
 *
 * Traffic itself is bridged from our existing Xray TUN interface into `127.0.0.1:10810`
 * (SOCKS5), keeping zero collision with `libv2ray.aar`'s Go runtime.
 */
object FirefoxCoreManager {
    const val DASHBOARD_HOST = "127.0.0.1"
    const val DASHBOARD_PORT = 10820
    const val PROXY_HOST = "127.0.0.1"
    const val PROXY_PORT = 10810

    const val FIREFOX_USER_AGENT =
        "Mozilla/5.0 (Android 14; Mobile; rv:145.0) Gecko/145.0 Firefox/145.0"

    fun loginUrl(email: String = ""): String {
        val clean = email.trim()
        val base = "https://accounts.firefox.com/?context=fx_desktop_v3&service=sync&action=email"
        return if (clean.isEmpty()) base else "$base&email=${java.net.URLEncoder.encode(clean, "UTF-8")}"
    }

    private val SESSION_TOKEN_REGEX = Regex("^[0-9a-f]{64}$")

    fun normalizeSessionToken(raw: String): String = raw.trim().lowercase()

    fun isValidSessionToken(raw: String): Boolean = SESSION_TOKEN_REGEX.matches(normalizeSessionToken(raw))

    fun normalizeBrowserEmail(capturedEmail: String, fallbackEmail: String): String {
        val c = capturedEmail.trim()
        return if (c.isNotEmpty()) c else fallbackEmail.trim()
    }

    /**
     * Serializes a WebChannel `messageId` value while preserving its exact JSON type
     * (`null`, number, boolean, or string) so accounts.firefox.com matches the reply to its request.
     */
    fun toJsonLiteral(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is Boolean -> value.toString()
        is Number -> {
            val s = value.toString()
            if (s == "NaN" || s == "Infinity" || s == "-Infinity") "null" else s
        }
        else -> JSONObject.quote(value.toString())
    }

    fun buildWebChannelReplyJs(
        id: String,
        messageId: Any?,
        command: String,
        dataJson: String,
    ): String {
        val idLit = JSONObject.quote(id)
        val msgIdLit = toJsonLiteral(messageId)
        val cmdLit = JSONObject.quote(command)
        return "window.__armanReply && window.__armanReply($idLit, $msgIdLit, $cmdLit, $dataJson)"
    }

    /**
     * WebChannel JS hook matching Firefox desktop's `fxaccounts:login` message protocol.
     * Uses capture-phase listeners on both `window` and `document` so events are captured even if
     * the page stops propagation, and re-injection is safe across SPA navigations.
     */
    fun buildWebChannelHookJs(): String = """
(function () {
  var send = function (o) { try { ArmanFxa.postMessage(JSON.stringify(o)); } catch (e) {} };
  if (!window.__armanHooked) {
    window.__armanHooked = true;
    var onChannel = function (e) {
      var d = e.detail;
      if (typeof d === 'string') { try { d = JSON.parse(d); } catch (err) { return; } }
      if (d && d.message) send({ kind: 'webchannel', detail: d });
    };
    window.addEventListener('WebChannelMessageToChrome', onChannel, true);
    document.addEventListener('WebChannelMessageToChrome', onChannel, true);
  }
  window.__armanReply = function (id, messageId, command, data) {
    var detail = { id: id, message: { messageId: messageId, command: command, data: data } };
    window.dispatchEvent(new CustomEvent('WebChannelMessageToContent', { detail: detail }));
    document.dispatchEvent(new CustomEvent('WebChannelMessageToContent', { detail: detail }));
  };
})();
""".trimIndent()

    /**
     * Percent-encodes one URL path segment (RFC 3986). `URLEncoder` is for
     * `application/x-www-form-urlencoded` bodies, not paths: it leaves `*`
     * raw and encodes `~`, so an account id containing those characters did
     * not round-trip through the core router the way the dashboard's
     * `encodeURIComponent(account.id)` does.
     */
    fun encodePathSegment(raw: String): String {
        val unreserved = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        val out = StringBuilder()
        for (byte in raw.trim().toByteArray(Charsets.UTF_8)) {
            val value = byte.toInt() and 0xFF
            val ch = value.toChar()
            if (ch in unreserved) {
                out.append(ch)
            } else {
                out.append('%')
                out.append("0123456789ABCDEF"[value shr 4])
                out.append("0123456789ABCDEF"[value and 0x0F])
            }
        }
        return out.toString()
    }

    /** Normalizes a `dashboard.addr` value to a bare `host:port`. */
    fun normalizeDashboardAddr(raw: String?): String? {
        var clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        clean = clean.removePrefix("http://").removePrefix("https://").trimEnd('/')
        return clean.takeIf { it.contains(':') && !it.contains('/') && !it.contains(' ') }
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).trim().takeIf { it.isNotEmpty() } else null

    private fun JSONObject.optBooleanOrNull(key: String): Boolean? =
        if (has(key) && !isNull(key)) optBoolean(key) else null

    /**
     * Parses the core's `/api/accounts` payload. Field spellings have varied
     * across core builds (`name` vs `label`, `active` vs `is_active`, quota
     * nested under `usage` vs flat), and a blank `id` made every account
     * action fail with "Invalid account id", so fall back instead of
     * trusting exactly one spelling.
     */
    fun parseAccounts(obj: JSONObject): List<FirefoxAccount> {
        val arr = obj.optJSONArray("accounts") ?: JSONArray()
        val list = ArrayList<FirefoxAccount>(arr.length())
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            val u = a.optJSONObject("usage")
            val email = a.optStringOrNull("email").orEmpty()
            val id = a.optStringOrNull("id")
                ?: a.optStringOrNull("account_id")
                ?: a.optStringOrNull("uid")
                ?: email
            if (id.isEmpty()) continue
            val limit = u?.optLong("limit_bytes", 0L)?.takeIf { it > 0L }
                ?: a.optLong("limit_bytes", 0L)
            val rem = u?.optLong("remaining_bytes", 0L)?.takeIf { it > 0L }
                ?: a.optLong("remaining_bytes", 0L)
            val unlimited = u?.optBooleanOrNull("unlimited")
                ?: a.optBooleanOrNull("unlimited")
                ?: a.optBooleanOrNull("quota_unlimited")
                ?: false
            val used = if (unlimited || limit <= 0L) 0L else (limit - rem).coerceAtLeast(0L)
            val usedPercent = a.optDouble("used_percent", Double.NaN)
                .takeIf { !it.isNaN() }
                ?: if (!unlimited && limit > 0L) used * 100.0 / limit else 0.0
            list.add(
                FirefoxAccount(
                    id = id,
                    email = email.ifEmpty { id.takeIf { it.contains('@') }.orEmpty() },
                    name = a.optStringOrNull("name")
                        ?: a.optStringOrNull("label")
                        ?: email,
                    enabled = a.optBooleanOrNull("enabled") ?: true,
                    active = a.optBooleanOrNull("active")
                        ?: a.optBooleanOrNull("is_active")
                        ?: false,
                    status = a.optStringOrNull("status").orEmpty(),
                    reason = a.optStringOrNull("reason")
                        ?: a.optStringOrNull("reason_detail")
                        ?: "",
                    usedBytes = used,
                    limitBytes = limit,
                    remainingBytes = rem,
                    usedPercent = usedPercent,
                    unlimited = unlimited,
                    reasonCode = a.optStringOrNull("reason_code").orEmpty(),
                    usageCheckedAt = u?.optStringOrNull("checked_at")
                        ?: a.optStringOrNull("checked_at")
                        ?: "",
                ),
            )
        }
        return list
    }

    /** Local state to show as soon as the core accepts an account action. */
    fun applyOptimisticAccountAction(
        accounts: List<FirefoxAccount>,
        id: String,
        action: String,
    ): List<FirefoxAccount> = when (action) {
        "remove" -> accounts.filterNot { it.id == id }
        "activate" -> accounts.map {
            if (it.id == id) {
                it.copy(active = true, enabled = true, status = "ready", reason = "", reasonCode = "")
            } else {
                it.copy(active = false)
            }
        }
        else -> accounts
    }

    /** Whether a freshly read account list proves [action] took effect. */
    fun accountActionConfirmed(
        accounts: List<FirefoxAccount>,
        id: String,
        action: String,
    ): Boolean = when (action) {
        "remove" -> accounts.none { it.id == id }
        "activate" -> accounts.any { it.id == id && it.active }
        // Refresh is the "is this account still usable" test: the account
        // must still be listed after the core re-read its quota/status.
        "refresh" -> accounts.any { it.id == id }
        else -> true
    }

    /**
     * Some core handlers answer HTTP 200 with an `error` field (or
     * `ok: false`); treating that as success made remove/refresh look
     * done while nothing had changed.
     */
    fun throwIfApiError(obj: JSONObject) {
        val error = obj.optStringOrNull("error")
        if (error != null) throw IllegalStateException(error)
        if (obj.has("ok") && !obj.isNull("ok") && !obj.optBoolean("ok", true)) {
            throw IllegalStateException("Firefox core rejected the request")
        }
    }

    fun buildPingLocationsBody(codes: List<String>, fresh: Boolean = true): String {
        val arr = JSONArray()
        codes.forEach { code ->
            val clean = code.trim()
            if (clean.isNotEmpty()) arr.put(clean)
        }
        return JSONObject()
            .put("codes", arr)
            .put("fresh", fresh)
            .put("stream", false)
            .toString()
    }

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val http = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    // Pinging all Fastly/Firefox locations can exceed 25s on slow networks.
    private val pingHttp = http.newBuilder()
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(95, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(FirefoxUiState())
    val state: StateFlow<FirefoxUiState> = _state.asStateFlow()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stdinKeepAlive: OutputStream? = null

    @Volatile
    private var dataDir: File? = null

    @Volatile
    private var dashboardAddr: String = "$DASHBOARD_HOST:$DASHBOARD_PORT"

    fun getDataDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "firefox_core")
        if (!dir.exists()) dir.mkdirs()
        dataDir = dir
        return dir
    }

    private fun readLocalToken(dir: File): String? {
        val f = File(dir, "local-api.token")
        if (!f.exists()) return null
        return runCatching { f.readText(Charsets.UTF_8).trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun readDashboardAddr(dir: File): String? {
        val f = File(dir, "dashboard.addr")
        if (!f.exists()) return null
        return normalizeDashboardAddr(runCatching { f.readText(Charsets.UTF_8) }.getOrNull())
    }

    private fun ensureInitialAssets(context: Context, dir: File) {
        val roots = File(dir, "extra-roots.pem")
        if (!roots.exists()) {
            runCatching {
                context.assets.open("arman-extra-roots.pem").use { input ->
                    roots.outputStream().use { out -> input.copyTo(out) }
                }
            }
        }
        val cfgFile = File(dir, "config.json")
        if (!cfgFile.exists()) {
            val initial = JSONObject().apply {
                put(
                    "dashboard",
                    JSONObject()
                        .put("listen", "$DASHBOARD_HOST:$DASHBOARD_PORT"),
                )
                put(
                    "proxy",
                    JSONObject()
                        .put("listen", "$PROXY_HOST:$PROXY_PORT")
                        .put("idle_sleep", "0s"),
                )
            }
            cfgFile.writeText(initial.toString(2), Charsets.UTF_8)
        }
    }

    private fun isProcessAlive(): Boolean {
        val p = process ?: return false
        return try {
            p.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }
    }

    /** Serializes daemon spawn/adopt/kill so UI, VPN and auto-ping cannot race two spawns. */
    private val ensureMutex = Mutex()

    // Short-timeout client for the exit call: a wedged daemon must not
    // hold stop() hostage for the normal 25s read timeout.
    private val exitHttp = http.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    /**
     * Probes a daemon that may already be running — ours from earlier in
     * this process, or an orphan left by a previous app process (the
     * daemon outlives the app). A healthy one is adopted: spawning a
     * second daemon would fight the orphan over the dashboard/proxy
     * ports while the orphan keeps the signed-in session.
     */
    private suspend fun probeExistingDaemon(dir: File): Boolean {
        val token = readLocalToken(dir) ?: return false
        val addr = readDashboardAddr(dir) ?: return false
        dashboardAddr = addr
        repeat(2) { attempt ->
            val st = runCatching { apiGet("/api/status", token, client = exitHttp) }.getOrNull()
            if (st != null) {
                _state.update { it.copy(coreRunning = true, coreReady = true, coreError = "") }
                applyStatusJson(st)
                runCatching { refreshAccountsInternal(token) }
                return true
            }
            if (attempt == 0) delay(400L)
        }
        return false
    }

    private fun hasDaemonFiles(dir: File): Boolean =
        File(dir, "local-api.token").exists() || File(dir, "dashboard.addr").exists()

    /**
     * Kills daemon processes that are not answering (stale orphan or
     * wedged child) so a fresh spawn can bind the dashboard/proxy ports.
     * Only same-uid processes are visible in /proc, and the match is our
     * own bundled binary name, so this can never hit another app.
     */
    private fun killStaleDaemonProcesses() {
        val ownPid = android.os.Process.myPid()
        val proc = File("/proc")
        val entries = runCatching { proc.listFiles() }.getOrNull() ?: return
        for (entry in entries) {
            val pid = entry.name.toIntOrNull() ?: continue
            if (pid == ownPid) continue
            val cmdline = runCatching {
                File(entry, "cmdline").readBytes().toString(Charsets.UTF_8)
            }.getOrNull() ?: continue
            if (cmdline.contains("libarmancore.so")) {
                runCatching { android.os.Process.killProcess(pid) }
            }
        }
    }

    private suspend fun killOwnProcess() {
        val p = process ?: return
        process = null
        runCatching { stdinKeepAlive?.close() }
        stdinKeepAlive = null
        runCatching { p.destroy() }
        repeat(10) {
            val alive = try {
                p.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
            if (!alive) return
            delay(100L)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { p.destroyForcibly() }
        }
    }

    private fun spawnDaemon(
        appCtx: Context,
        dir: File,
        lastStderr: java.util.concurrent.atomic.AtomicReference<String>,
    ): Boolean {
        val bin = File(appCtx.applicationInfo.nativeLibraryDir, "libarmancore.so")
        if (!bin.exists()) {
            _state.update { it.copy(coreRunning = false, coreReady = false, coreError = "libarmancore.so missing") }
            return false
        }
        ensureInitialAssets(appCtx, dir)
        val staleToken = File(dir, "local-api.token")
        if (staleToken.exists()) staleToken.delete()
        val staleAddr = File(dir, "dashboard.addr")
        if (staleAddr.exists()) staleAddr.delete()

        val tz = TimeZone.getDefault()
        val offsetSec = tz.getOffset(System.currentTimeMillis()) / 1000
        val apexDir = File("/apex/com.android.conscrypt/cacerts")
        val sysDir = if (apexDir.exists()) apexDir.absolutePath else "/system/etc/security/cacerts"
        val certDirs = "$sysDir:/data/misc/keychain/certs-added"
        val rootsFile = File(dir, "extra-roots.pem")

        // The WARP engine ships beside the core as libaether.so;
        // without registering it the core has no fallback route
        // to Mozilla when guardian answers HTTP 406.
        val warpEngine = File(appCtx.applicationInfo.nativeLibraryDir, "libaether.so")
        val cmd = mutableListOf(
            bin.absolutePath,
            "-data-dir",
            dir.absolutePath,
            "-tz",
            tz.id,
            "-tz-offset",
            offsetSec.toString(),
        )
        if (warpEngine.exists()) {
            cmd += listOf("-warp-engine", warpEngine.absolutePath)
        }
        val pb = ProcessBuilder(cmd)
        pb.directory(dir)
        val env = pb.environment()
        env["SSL_CERT_DIR"] = certDirs
        if (rootsFile.exists()) env["SSL_CERT_FILE"] = rootsFile.absolutePath
        env["TZ"] = tz.id
        env["HOME"] = dir.absolutePath

        val started = runCatching { pb.start() }.getOrElse { e ->
            _state.update {
                it.copy(coreRunning = false, coreReady = false, coreError = e.message ?: "start failed")
            }
            return false
        }
        process = started
        // Keep stdin pipe open so daemon stays alive cleanly.
        stdinKeepAlive = started.outputStream
        _state.update { it.copy(coreRunning = true, coreReady = false, coreError = "") }

        // Drain stdout/stderr asynchronously to avoid pipe blocking.
        scope.launch {
            runCatching {
                started.errorStream.bufferedReader().forEachLine { line ->
                    if (line.isNotBlank()) lastStderr.set(line.take(180))
                }
            }
        }
        scope.launch {
            runCatching { started.inputStream.bufferedReader().forEachLine { } }
        }
        return true
    }

    /** Waits up to 12s for the dashboard address, token and `/api/status`. */
    private suspend fun waitForDaemonReady(
        dir: File,
        lastStderr: java.util.concurrent.atomic.AtomicReference<String>,
    ): Boolean {
        var lastApiErr = ""
        repeat(48) {
            if (!isProcessAlive()) {
                _state.update {
                    it.copy(
                        coreRunning = false,
                        coreReady = false,
                        coreError = lastStderr.get().ifBlank { lastApiErr.ifBlank { "Firefox core exited" } },
                    )
                }
                return false
            }
            val addr = readDashboardAddr(dir)
            val token = readLocalToken(dir)
            if (addr != null && token != null) {
                dashboardAddr = addr
                val stRes = runCatching { apiGet("/api/status", token) }
                val st = stRes.getOrNull()
                if (st != null) {
                    _state.update { it.copy(coreReady = true, coreError = "") }
                    applyStatusJson(st)
                    runCatching { refreshAccountsInternal(token) }
                    return true
                } else {
                    lastApiErr = stRes.exceptionOrNull()?.message.orEmpty()
                }
            }
            delay(250L)
        }
        _state.update {
            it.copy(
                coreReady = false,
                coreError = lastApiErr.ifBlank { "Firefox core API timeout" },
            )
        }
        return false
    }

    suspend fun ensureRunning(context: Context): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val dir = getDataDir(appCtx)
        ensureMutex.withLock {
            // Adopt a healthy daemon if one is already answering,
            // whether we spawned it or a previous app process left it.
            if (probeExistingDaemon(dir)) return@withLock true
            // Nothing healthy answering: any daemon still around is
            // stale or wedged. Kill it so the fresh spawn can bind —
            // previously the wedged process was left alive and every
            // later ensureRunning just waited on it again, forever.
            if (isProcessAlive() || hasDaemonFiles(dir)) {
                killOwnProcess()
                killStaleDaemonProcesses()
                delay(300L)
            }
            val lastStderr = java.util.concurrent.atomic.AtomicReference("")
            repeat(2) { attempt ->
                if (!spawnDaemon(appCtx, dir, lastStderr)) return@withLock false
                if (waitForDaemonReady(dir, lastStderr)) return@withLock true
                // Live-but-unready after the full timeout (or exited):
                // kill and retry once instead of leaving a zombie.
                killOwnProcess()
                killStaleDaemonProcesses()
                if (attempt == 0) delay(300L)
            }
            _state.update { it.copy(coreRunning = false, coreReady = false) }
            false
        }
    }

    fun stop() {
        val p = process
        val dir = dataDir
        scope.launch {
            withContext(NonCancellable) {
                val token = dir?.let { readLocalToken(it) }
                if (token != null) {
                    runCatching { apiPost("/api/app/exit", "{}", token, client = exitHttp) }
                }
                delay(250L)
                runCatching { stdinKeepAlive?.close() }
                stdinKeepAlive = null
                runCatching { p?.destroy() }
                // Do not clear a newer spawn that replaced this process.
                if (process === p) process = null
                _state.update { it.copy(coreRunning = false, coreReady = false, phase = "off", proxyListen = "") }
            }
        }
    }

    /**
     * Power-off on this manager's own scope, non-cancellable: used when
     * the VPN service is being destroyed and its scope is about to be
     * cancelled, which used to silently drop the power-off and leave
     * Firefox powered with no tunnel.
     */
    fun powerOffInBackground() {
        scope.launch {
            withContext(NonCancellable) {
                setPower(false)
            }
        }
    }

    /**
     * The dashboard address is ephemeral (the core rewrites
     * `dashboard.addr` when it restarts or moves), while the token was
     * already re-read per request. Caching only the address meant every
     * account action after a core restart went to a dead port even though
     * the account list from before was still on screen.
     */
    private fun apiUrl(path: String): String {
        dataDir?.let { dir -> readDashboardAddr(dir)?.let { dashboardAddr = it } }
        return "http://$dashboardAddr$path"
    }

    private fun executeApi(req: Request, client: OkHttpClient = http): JSONObject {
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val msg = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                throw IllegalStateException(msg.ifBlank { "HTTP ${res.code}" })
            }
            // Not throwIfApiError here: sign-in polling legitimately
            // returns an `error` field for a failed step.
            return if (body.isBlank()) JSONObject() else JSONObject(body)
        }
    }

    private fun apiGet(
        path: String,
        token: String,
        client: OkHttpClient = http,
    ): JSONObject {
        val req = Request.Builder()
            .url(apiUrl(path))
            .header("X-Local-Token", token)
            .get()
            .build()
        return executeApi(req, client)
    }

    private fun apiPost(
        path: String,
        jsonBody: String,
        token: String,
        client: OkHttpClient = http,
    ): JSONObject {
        val req = Request.Builder()
            .url(apiUrl(path))
            .header("X-Local-Token", token)
            .post(jsonBody.toRequestBody(jsonType))
            .build()
        return executeApi(req, client)
    }

    private fun apiDelete(path: String, token: String): JSONObject {
        // The core's own dashboard sends a JSON body on every non-GET
        // request, DELETE included; a body-less DELETE was rejected as an
        // invalid request body, so accounts could never be removed.
        val req = Request.Builder()
            .url(apiUrl(path))
            .header("X-Local-Token", token)
            .delete("{}".toRequestBody(jsonType))
            .build()
        return executeApi(req)
    }

    private fun requireToken(): String {
        val dir = dataDir ?: throw IllegalStateException("Firefox core not initialized")
        return readLocalToken(dir) ?: throw IllegalStateException("Firefox core API not ready")
    }

    private fun applyStatusJson(obj: JSONObject) {
        val stObj = obj.optJSONObject("state")
        val proxyObj = obj.optJSONObject("proxy")
        val exitObj = obj.optJSONObject("exit")
        _state.update {
            it.copy(
                phase = stObj?.optString("phase", "off") ?: "off",
                phaseMessage = stObj?.optString("message", "") ?: "",
                selection = obj.optString("selection", ""),
                selectionName = obj.optString("selection_name", ""),
                proxyListen = proxyObj?.optString("listen", "") ?: "",
                exitIp = exitObj?.optString("ipv4", "") ?: "",
                exitCountryCode = exitObj?.optString("country_code", "") ?: "",
            )
        }
    }

    /**
     * Best-effort status + accounts sync for boot/sign-in paths.
     * Returns whether the account list was actually re-read; callers that
     * report success to the user must not ignore a `false` here (that is
     * how a removed account stayed on screen and a refreshed account
     * kept showing its old active/quota state).
     */
    suspend fun refreshStatusAndAccounts(): Boolean = withContext(Dispatchers.IO) {
        val token = runCatching { requireToken() }.getOrNull() ?: return@withContext false
        runCatching { applyStatusJson(apiGet("/api/status", token)) }
        runCatching { refreshAccountsInternal(token) }.isSuccess
    }

    private fun refreshAccountsInternal(token: String): List<FirefoxAccount> {
        val list = parseAccounts(apiGet("/api/accounts", token))
        _state.update { it.copy(accounts = list) }
        return list
    }

    /**
     * After the core accepts an account action its account list can lag
     * behind for a moment (the dashboard waits 600ms before reloading).
     * Show the accepted change immediately, then re-read until the list
     * proves it took effect instead of letting one stale read resurrect a
     * removed account or clear the active flag again. If the core never
     * confirms, restore its last list and report the failure honestly.
     */
    private suspend fun syncAccountAction(id: String, action: String, token: String) {
        val before = _state.value.accounts
        _state.update { it.copy(accounts = applyOptimisticAccountAction(it.accounts, id, action)) }
        var lastServerList: List<FirefoxAccount>? = null
        var lastError: Throwable? = null
        repeat(4) { attempt ->
            delay(if (attempt == 0) 600L else 500L)
            val result = runCatching { refreshAccountsInternal(token) }
            val serverList = result.getOrNull()
            if (serverList != null) {
                lastServerList = serverList
                if (accountActionConfirmed(serverList, id, action)) {
                    runCatching { applyStatusJson(apiGet("/api/status", token)) }
                    return
                }
                // Stale list: keep the optimistic state while retrying.
                _state.update {
                    it.copy(accounts = applyOptimisticAccountAction(serverList, id, action))
                }
            } else {
                lastError = result.exceptionOrNull()
            }
        }
        _state.update { it.copy(accounts = lastServerList ?: before) }
        throw IllegalStateException(
            lastError?.message
                ?: "Firefox core did not confirm the account change",
        )
    }

    /**
     * Mozilla's guardian sits behind Fastly bot protection: on some
     * networks/phones it answers HTTP 406 (challenge not accepted) even
     * though account and server list already loaded. That is transient
     * and network-dependent, not an account problem, so map raw core
     * errors to a friendly FA/EN message and retry transient ones
     * instead of showing «guardian returned HTTP 406».
     */
    fun guardianHttpCode(raw: String): Int? =
        Regex("""HTTP\s+(\d{3})""").find(raw)?.groupValues?.get(1)?.toIntOrNull()

    fun isTransientGuardianError(raw: String): Boolean {
        val code = guardianHttpCode(raw)
        if (code != null) return code == 406 || code == 408 || code == 429 || code in 500..599
        val lower = raw.lowercase()
        return "timed out" in lower || "timeout" in lower || "connection reset" in lower
    }

    fun friendlyFirefoxError(raw: String, fa: Boolean): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return clean
        return when (guardianHttpCode(clean)) {
            406 -> if (fa) "سرور موزیلا درخواست رو رد کرد (چالش ضدربات) و مسیر جایگزین WARP هم جواب نداد. چند لحظه صبر کن و دوباره تلاش کن."
            else "Mozilla rejected the request (bot challenge) and the WARP fallback route did not get through either. Wait a moment and retry."
            401, 403 -> if (fa) "نشست فایرفاکس معتبر نیست؛ یک بار خارج شو و دوباره وارد شو."
            else "Your Firefox session is no longer valid; sign out and sign in again."
            451 -> if (fa) "سرور موزیلا از این منطقه درخواست رو قبول نمی‌کنه؛ با یک شبکه یا آی‌پی دیگه تلاش کن."
            else "Mozilla does not accept requests from this region; try another network or IP."
            429 -> if (fa) "درخواست‌ها زیاد شدن؛ چند لحظه صبر کن و دوباره تلاش کن."
            else "Too many requests; wait a moment and retry."
            in 500..599 -> if (fa) "سرور موزیلا موقتاً در دسترس نیست؛ کمی بعد دوباره تلاش کن."
            else "Mozilla's server is temporarily unavailable; try again shortly."
            else -> clean
        }
    }

    /** Retries [block] on transient guardian errors (406/429/5xx/timeout). */
    private suspend fun <T> withGuardianRetry(block: () -> T): T {
        var last: Throwable? = null
        repeat(3) { attempt ->
            try {
                return block()
            } catch (e: Throwable) {
                last = e
                if (attempt == 2 || !isTransientGuardianError(e.message.orEmpty())) throw e
                delay(if (attempt == 0) 1500L else 3500L)
            }
        }
        throw last ?: IllegalStateException("Firefox request failed")
    }

    suspend fun setPower(on: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val token = requireToken()
            // HTTP 200 with an `error` field is a rejection, not success
            // (same rule the account actions already follow); treating it
            // as success left the UI claiming Firefox was powered on/off
            // when the core had refused.
            throwIfApiError(apiPost("/api/power", JSONObject().put("on", on).toString(), token))
            refreshStatusAndAccounts()
            Result.success(Unit)
        } catch (ce: CancellationException) {
            // runCatching used to swallow this, so a disconnect during
            // power-on surfaced as a normal failure and the caller ran
            // its error teardown over the disconnect.
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun waitForProxyAddress(timeoutMs: Long = 22_000L): Pair<String, Int>? = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val token = runCatching { requireToken() }.getOrNull() ?: break
            val status = runCatching { apiGet("/api/status", token) }.getOrNull()
            if (status != null) {
                applyStatusJson(status)
                val listen = status.optJSONObject("proxy")?.optString("listen", "").orEmpty()
                val phase = status.optJSONObject("state")?.optString("phase", "").orEmpty()
                if (listen.isNotEmpty() && phase == "running") {
                    val parsed = parseHostPort(listen)
                    if (parsed != null) return@withContext parsed
                }
            }
            delay(400L)
        }
        null
    }

    fun parseHostPort(listen: String): Pair<String, Int>? {
        val clean = listen.trim()
        val idx = clean.lastIndexOf(':')
        if (idx <= 0 || idx >= clean.lastIndex) return null
        val host = clean.substring(0, idx).trim('[', ']').let {
            if (it.isBlank() || it == "0.0.0.0" || it == "::") "127.0.0.1" else it
        }
        val port = clean.substring(idx + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return host to port
    }

    private fun parseSignIn(obj: JSONObject): FirefoxSignInState = FirefoxSignInState(
        id = obj.optString("id"),
        email = obj.optString("email"),
        step = obj.optString("step"),
        message = obj.optString("message"),
        error = obj.optString("error"),
        captcha = obj.optString("captcha"),
        accountId = obj.optString("account_id"),
    )

    suspend fun startBrowserSignIn(email: String, sessionToken: String): Result<FirefoxSignInState> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanEmail = email.trim()
                val cleanToken = normalizeSessionToken(sessionToken)
                val body = JSONObject().put("email", cleanEmail).put("session_token", cleanToken).toString()
                parseSignIn(apiPost("/api/signin/browser", body, requireToken()))
            }
        }

    suspend fun startDirectSignIn(email: String, password: String): Result<FirefoxSignInState> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject().put("email", email).put("password", password).toString()
                parseSignIn(apiPost("/api/signin", body, requireToken()))
            }
        }

    suspend fun pollSignIn(id: String): Result<FirefoxSignInState> = withContext(Dispatchers.IO) {
        runCatching { parseSignIn(apiGet("/api/signin/$id", requireToken())) }
    }

    suspend fun answerSignIn(id: String, value: String): Result<FirefoxSignInState> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("value", value).toString()
            parseSignIn(apiPost("/api/signin/$id", body, requireToken()))
        }
    }

    suspend fun cancelSignIn(id: String) = withContext(Dispatchers.IO) {
        val enc = encodePathSegment(id)
        if (enc.isEmpty()) return@withContext
        runCatching { apiDelete("/api/signin/$enc", requireToken()) }
    }

    suspend fun activateAccount(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (id.isBlank()) throw IllegalArgumentException("Invalid account id")
            val token = requireToken()
            withGuardianRetry {
                throwIfApiError(apiPost("/api/accounts/${encodePathSegment(id)}/activate", "{}", token))
            }
            syncAccountAction(id, "activate", token)
            Unit
        }
    }

    suspend fun refreshAccount(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (id.isBlank()) throw IllegalArgumentException("Invalid account id")
            val token = requireToken()
            // Re-reading quota talks to Mozilla and can take far longer
            // than the 25s default on a slow network; the dashboard fetch
            // has no such cap. A premature timeout left the account
            // "busy" and the test looking broken.
            withGuardianRetry {
                throwIfApiError(
                    apiPost("/api/accounts/${encodePathSegment(id)}/refresh", "{}", token, client = pingHttp),
                )
            }
            syncAccountAction(id, "refresh", token)
            Unit
        }
    }

    suspend fun removeAccount(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (id.isBlank()) throw IllegalArgumentException("Invalid account id")
            val token = requireToken()
            throwIfApiError(apiDelete("/api/accounts/${encodePathSegment(id)}", token))
            syncAccountAction(id, "remove", token)
            Unit
        }
    }

    private fun parseLocationsArray(arr: JSONArray): List<FirefoxLocation> {
        val out = ArrayList<FirefoxLocation>(arr.length())
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i) ?: continue
            val err = l.optString("ping_error").ifBlank { l.optString("error") }
            out.add(
                FirefoxLocation(
                    code = l.optString("code"),
                    name = l.optString("name"),
                    city = l.optString("city"),
                    recommended = l.optBoolean("recommended", false),
                    pingMs = l.optLong("ping_ms", 0L),
                    pingError = err,
                ),
            )
        }
        return out
    }

    suspend fun loadLocations(): Result<List<FirefoxLocation>> = withContext(Dispatchers.IO) {
        runCatching {
            val obj = apiGet("/api/locations", requireToken())
            val arr = obj.optJSONArray("locations") ?: JSONArray()
            val out = parseLocationsArray(arr)
            _state.update { it.copy(locations = out) }
            out
        }
    }

    suspend fun pingLocations(): Result<FirefoxPingSummary> = withContext(Dispatchers.IO) {
        if (_state.value.isPinging) {
            return@withContext Result.failure(IllegalStateException("Ping already running"))
        }
        _state.update { it.copy(isPinging = true) }
        try {
            runCatching {
                val token = requireToken()
                var current = _state.value.locations
                if (current.isEmpty()) {
                    current = loadLocations().getOrThrow()
                }
                val codes = current.map { it.code }.filter { it.isNotBlank() }
                if (codes.isEmpty()) {
                    throw IllegalStateException("No servers available to test")
                }
                val body = buildPingLocationsBody(codes, fresh = true)
                val res = apiPost("/api/locations/ping", body, token, client = pingHttp)
                val returnedArr = res.optJSONArray("locations")
                if (returnedArr != null && returnedArr.length() > 0) {
                    val byCode = parseLocationsArray(returnedArr).associateBy { it.code.lowercase() }
                    val merged = current.map { loc ->
                        val p = byCode[loc.code.lowercase()]
                        if (p != null) {
                            loc.copy(
                                pingMs = p.pingMs,
                                pingError = p.pingError,
                            )
                        } else loc
                    }.sortedWith(
                        compareBy<FirefoxLocation> {
                            if (it.pingMs > 0L) 0 else 1
                        }.thenBy { if (it.pingMs > 0L) it.pingMs else Long.MAX_VALUE },
                    )
                    _state.update { it.copy(locations = merged) }
                }
                // Also sync server-persisted locations silently.
                runCatching { loadLocations() }
                val latest = _state.value.locations
                val answered = latest.filter { it.pingMs > 0L }.sortedBy { it.pingMs }
                val fastest = answered.firstOrNull()
                FirefoxPingSummary(
                    answered = answered.size,
                    total = codes.size,
                    fastestName = fastest?.name?.ifBlank { fastest.code }.orEmpty(),
                    fastestMs = fastest?.pingMs ?: 0L,
                )
            }
        } finally {
            _state.update { it.copy(isPinging = false) }
        }
    }

    suspend fun setLocation(countryCode: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val token = requireToken()
            throwIfApiError(
                apiPost("/api/location", JSONObject().put("country", countryCode).toString(), token),
            )
            refreshStatusAndAccounts()
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    @Volatile
    private var autoPingedOnLaunch = false

    /**
     * Launch auto-ping only makes sense for someone who actually uses
     * Firefox: the engine is selected, a session/account exists on disk,
     * or the core is already up. Spawning the daemon (and pinging every
     * location) on every launch for users who never touched Firefox
     * wasted battery/data and left an orphan daemon behind.
     */
    fun shouldAutoPing(
        engineIsFirefox: Boolean,
        hasSessionOnDisk: Boolean,
        coreAlreadyActive: Boolean,
    ): Boolean = engineIsFirefox || hasSessionOnDisk || coreAlreadyActive

    /**
     * Whether the daemon's data dir holds anything beyond the files we
     * or a bare spawn create (config, roots, dashboard addr/token) —
     * i.e. account/session state from real use. Does not create the dir.
     */
    private fun hasSessionOnDisk(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val transient = setOf("config.json", "extra-roots.pem", "dashboard.addr", "local-api.token")
        if (dir.listFiles()?.any { it.name !in transient } == true) return true
        // The daemon may keep accounts inside config.json itself (our
        // initial config has only dashboard/proxy), so a non-empty
        // accounts list or an account email there also proves real use.
        val cfg = File(dir, "config.json")
        if (!cfg.isFile) return false
        val root = runCatching { JSONObject(cfg.readText(Charsets.UTF_8)) }.getOrNull()
            ?: return false
        return jsonHasAccount(root)
    }

    private fun jsonHasAccount(value: Any?): Boolean = when (value) {
        is JSONObject -> {
            val accounts = value.optJSONArray("accounts")
            if (accounts != null && accounts.length() > 0) {
                true
            } else if (value.optString("email").isNotBlank()) {
                true
            } else {
                value.keys().asSequence().any { jsonHasAccount(value.opt(it)) }
            }
        }
        is JSONArray -> (0 until value.length()).any { jsonHasAccount(value.opt(it)) }
        else -> false
    }

    suspend fun autoPingOnLaunch(context: Context) = withContext(Dispatchers.IO) {
        if (autoPingedOnLaunch) return@withContext
        val appCtx = context.applicationContext
        app.subscanner.android.scan.ScanManager.init(appCtx)
        val engineIsFirefox = app.subscanner.android.scan.ScanManager.state.value
            .settings.vpnEngine == app.subscanner.android.core.VpnEngine.FIREFOX
        val dir = File(appCtx.filesDir, "firefox_core")
        val coreAlreadyActive = _state.value.coreReady || _state.value.hasAccount
        if (!shouldAutoPing(engineIsFirefox, hasSessionOnDisk(dir), coreAlreadyActive)) {
            return@withContext
        }
        autoPingedOnLaunch = true
        runCatching {
            if (ensureRunning(context)) {
                refreshStatusAndAccounts()
                loadLocations()
                if (_state.value.locations.isNotEmpty() && !_state.value.isPinging) {
                    pingLocations()
                }
            }
        }
    }
}
