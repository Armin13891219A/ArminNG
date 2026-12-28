package app.subscanner.android.firefox

import android.content.Context
import kotlinx.coroutines.CoroutineScope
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

    fun encodePathSegment(raw: String): String =
        java.net.URLEncoder.encode(raw.trim(), "UTF-8").replace("+", "%20")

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
    private val startMutex = Mutex()

    private val http = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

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

    private fun hasPersistedFirefoxAccountData(context: Context): Boolean {
        val dir = File(context.applicationContext.filesDir, "firefox_core")
        if (!dir.exists() || !dir.isDirectory) return false
        val files = dir.listFiles() ?: return false
        return files.any { f ->
            f.isFile && f.name.lowercase().let { n ->
                n.contains("account") || n.contains("state") || n.contains("session") || n.endsWith(".db")
            } && f.length() > 16L
        }
    }

    private fun readLocalToken(dir: File): String? {
        val f = File(dir, "local-api.token")
        if (!f.exists()) return null
        return runCatching { f.readText(Charsets.UTF_8).trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun readDashboardAddr(dir: File): String? {
        val f = File(dir, "dashboard.addr")
        if (!f.exists()) return null
        return runCatching { f.readText(Charsets.UTF_8).trim() }.getOrNull()?.takeIf { it.contains(":") }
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

    suspend fun ensureRunning(context: Context): Boolean = withContext(Dispatchers.IO) {
        startMutex.withLock {
            val appCtx = context.applicationContext
            val dir = getDataDir(appCtx)
            if (isProcessAlive() && _state.value.coreReady) {
                return@withLock true
            }
            val lastStderr = java.util.concurrent.atomic.AtomicReference("")
            if (!isProcessAlive()) {
                val bin = File(appCtx.applicationInfo.nativeLibraryDir, "libarmancore.so")
                if (!bin.exists()) {
                    _state.update { it.copy(coreRunning = false, coreReady = false, coreError = "libarmancore.so missing") }
                    return@withLock false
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

                val pb = ProcessBuilder(
                    bin.absolutePath,
                    "-data-dir",
                    dir.absolutePath,
                    "-tz",
                    tz.id,
                    "-tz-offset",
                    offsetSec.toString(),
                )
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
                    return@withLock false
                }
                process = started
                stdinKeepAlive = started.outputStream
                _state.update { it.copy(coreRunning = true, coreError = "") }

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
            }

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
                    return@withLock false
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
                        return@withLock true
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
            false
        }
    }

    fun stop() {
        scope.launch { stopAndWait() }
    }

    suspend fun stopAndWait() = withContext(Dispatchers.IO) {
        startMutex.withLock {
            val p = process
            val dir = dataDir
            val token = dir?.let { readLocalToken(it) }
            if (token != null && isProcessAlive()) {
                runCatching { apiPost("/api/power", JSONObject().put("on", false).toString(), token) }
                runCatching { apiPost("/api/app/exit", "{}", token) }
                delay(220L)
            }
            runCatching { stdinKeepAlive?.close() }
            runCatching { p?.destroy() }
            process = null
            stdinKeepAlive = null
            _state.update { it.copy(coreRunning = false, coreReady = false, phase = "off", proxyListen = "") }
        }
    }

    private fun apiGet(path: String, token: String): JSONObject {
        val req = Request.Builder()
            .url("http://$dashboardAddr$path")
            .header("X-Local-Token", token)
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val msg = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                throw IllegalStateException(msg.ifBlank { "HTTP ${res.code}" })
            }
            return if (body.isBlank()) JSONObject() else JSONObject(body)
        }
    }

    private fun apiPost(
        path: String,
        jsonBody: String,
        token: String,
        client: OkHttpClient = http,
    ): JSONObject {
        val req = Request.Builder()
            .url("http://$dashboardAddr$path")
            .header("X-Local-Token", token)
            .post(jsonBody.toRequestBody(jsonType))
            .build()
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val msg = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                throw IllegalStateException(msg.ifBlank { "HTTP ${res.code}" })
            }
            return if (body.isBlank()) JSONObject() else JSONObject(body)
        }
    }

    private fun apiDelete(path: String, token: String): JSONObject {
        val req = Request.Builder()
            .url("http://$dashboardAddr$path")
            .header("X-Local-Token", token)
            .delete()
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val msg = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                throw IllegalStateException(msg.ifBlank { "HTTP ${res.code}" })
            }
            return if (body.isBlank()) JSONObject() else JSONObject(body)
        }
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

    suspend fun refreshStatusAndAccounts() = withContext(Dispatchers.IO) {
        val token = runCatching { requireToken() }.getOrNull() ?: return@withContext
        runCatching { applyStatusJson(apiGet("/api/status", token)) }
        runCatching { refreshAccountsInternal(token) }
    }

    private fun refreshAccountsInternal(token: String) {
        val obj = apiGet("/api/accounts", token)
        val arr = obj.optJSONArray("accounts") ?: JSONArray()
        val list = ArrayList<FirefoxAccount>(arr.length())
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            val u = a.optJSONObject("usage")
            val limit = u?.optLong("limit_bytes", 0L) ?: 0L
            val rem = u?.optLong("remaining_bytes", 0L) ?: 0L
            val unlimited = u?.optBoolean("unlimited", false) ?: false
            val used = if (unlimited || limit <= 0L) 0L else (limit - rem).coerceAtLeast(0L)
            list.add(
                FirefoxAccount(
                    id = a.optString("id"),
                    email = a.optString("email"),
                    name = a.optString("name"),
                    enabled = a.optBoolean("enabled", true),
                    active = a.optBoolean("active", false),
                    status = a.optString("status"),
                    reason = a.optString("reason"),
                    usedBytes = used,
                    limitBytes = limit,
                    remainingBytes = rem,
                    usedPercent = a.optDouble("used_percent", 0.0),
                    unlimited = unlimited,
                ),
            )
        }
        _state.update { it.copy(accounts = list) }
    }

    suspend fun setPower(on: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val token = requireToken()
            apiPost("/api/power", JSONObject().put("on", on).toString(), token)
            refreshStatusAndAccounts()
            Unit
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
        runCatching {
            val enc = encodePathSegment(id)
            if (enc.isEmpty()) throw IllegalArgumentException("Invalid sign-in id")
            parseSignIn(apiGet("/api/signin/$enc", requireToken()))
        }
    }

    suspend fun answerSignIn(id: String, value: String): Result<FirefoxSignInState> = withContext(Dispatchers.IO) {
        runCatching {
            val enc = encodePathSegment(id)
            if (enc.isEmpty()) throw IllegalArgumentException("Invalid sign-in id")
            val body = JSONObject().put("value", value).toString()
            parseSignIn(apiPost("/api/signin/$enc", body, requireToken()))
        }
    }

    suspend fun cancelSignIn(id: String) = withContext(Dispatchers.IO) {
        val enc = encodePathSegment(id)
        if (enc.isEmpty()) return@withContext
        runCatching { apiDelete("/api/signin/$enc", requireToken()) }
    }

    suspend fun activateAccount(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val enc = encodePathSegment(id)
            if (enc.isEmpty()) throw IllegalArgumentException("Invalid account id")
            val token = requireToken()
            apiPost("/api/accounts/$enc/activate", "{}", token)
            refreshStatusAndAccounts()
            Unit
        }
    }

    suspend fun refreshAccount(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val enc = encodePathSegment(id)
            if (enc.isEmpty()) throw IllegalArgumentException("Invalid account id")
            val token = requireToken()
            apiPost("/api/accounts/$enc/refresh", "{}", token)
            refreshStatusAndAccounts()
            Unit
        }
    }

    suspend fun removeAccount(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val enc = encodePathSegment(id)
            if (enc.isEmpty()) throw IllegalArgumentException("Invalid account id")
            val token = requireToken()
            apiDelete("/api/accounts/$enc", token)
            refreshStatusAndAccounts()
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
        runCatching {
            val token = requireToken()
            apiPost("/api/location", JSONObject().put("country", countryCode).toString(), token)
            refreshStatusAndAccounts()
            Unit
        }
    }

    @Volatile
    private var autoPingedOnLaunch = false

    /**
     * Only boots `libarmancore.so` and pings Firefox servers on app launch when the user actually
     * uses Firefox VPN or already has saved Firefox account state — avoids battery/RAM drain for Xray-only users.
     */
    suspend fun autoPingOnLaunch(context: Context, isFirefoxSelected: Boolean = false) = withContext(Dispatchers.IO) {
        if (autoPingedOnLaunch) return@withContext
        if (!isFirefoxSelected && !hasPersistedFirefoxAccountData(context)) return@withContext
        autoPingedOnLaunch = true
        runCatching {
            if (ensureRunning(context)) {
                refreshStatusAndAccounts()
                loadLocations()
                if (_state.value.hasAccount && _state.value.locations.isNotEmpty() && !_state.value.isPinging) {
                    pingLocations()
                }
            }
        }
    }
}