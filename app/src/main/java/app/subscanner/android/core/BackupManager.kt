package app.subscanner.android.core

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Versioned, password-encrypted backup & restore (PBKDF2WithHmacSHA256 + AES-256-GCM)
 * for migrating cleanly between differently signed builds (e.g. debug v1.0.21 -> release v1.1.0),
 * plus log sanitization for bug reports.
 */
object BackupManager {

    const val FORMAT_TAG = "subscanner-backup"
    const val CURRENT_FORMAT_VERSION = 1
    private const val KDF_NAME = "PBKDF2WithHmacSHA256"
    // OWASP-recommended work factor for PBKDF2-HMAC-SHA256. The count is stored in
    // each backup envelope and read back on restore, so older backups still import.
    private const val DEFAULT_ITERATIONS = 600_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    enum class BackupError {
        EMPTY_PASSPHRASE,
        WRONG_PASSPHRASE,
        CORRUPT_FILE,
        UNSUPPORTED_NEW_VERSION,
    }

    class BackupException(val error: BackupError, message: String) : Exception(message)

    data class BackupPayload(
        val linksText: String,
        val privateSubs: List<PrivateSub>,
        val pinnedNodes: List<PinnedNode>,
        val settings: ScanSettings,
    )

    fun exportEncrypted(
        payload: BackupPayload,
        passphrase: String,
        appVersionCode: Int,
        appVersionName: String,
        iterations: Int = DEFAULT_ITERATIONS,
    ): String {
        val cleanPass = passphrase.trim()
        if (cleanPass.isEmpty()) {
            throw BackupException(BackupError.EMPTY_PASSPHRASE, "Passphrase cannot be empty")
        }
        val plainJson = encodePayload(payload).toString().toByteArray(StandardCharsets.UTF_8)
        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val keyBytes = deriveKey(cleanPass, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val aad = "$FORMAT_TAG:v$CURRENT_FORMAT_VERSION".toByteArray(StandardCharsets.UTF_8)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val cipherBytes = cipher.doFinal(plainJson)
        keyBytes.fill(0)

        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val b64 = Base64.getEncoder()
        return JSONObject()
            .put("format", FORMAT_TAG)
            .put("formatVersion", CURRENT_FORMAT_VERSION)
            .put("createdAt", fmt.format(Date()))
            .put("appVersionCode", appVersionCode)
            .put("appVersionName", appVersionName)
            .put("kdf", KDF_NAME)
            .put("iterations", iterations)
            .put("saltB64", b64.encodeToString(salt))
            .put("ivB64", b64.encodeToString(iv))
            .put("cipherTextB64", b64.encodeToString(cipherBytes))
            .toString(2)
    }

    fun importEncrypted(envelopeText: String, passphrase: String): BackupPayload {
        val cleanPass = passphrase.trim()
        if (cleanPass.isEmpty()) {
            throw BackupException(BackupError.EMPTY_PASSPHRASE, "Passphrase cannot be empty")
        }
        val env = runCatching { JSONObject(envelopeText.trim()) }.getOrNull()
            ?: throw BackupException(BackupError.CORRUPT_FILE, "Invalid backup JSON file")
        val format = env.optString("format", "")
        if (format != FORMAT_TAG) {
            throw BackupException(BackupError.CORRUPT_FILE, "Unrecognized backup file format")
        }
        val version = env.optInt("formatVersion", -1)
        if (version <= 0) {
            throw BackupException(BackupError.CORRUPT_FILE, "Missing or invalid backup formatVersion")
        }
        if (version > CURRENT_FORMAT_VERSION) {
            throw BackupException(
                BackupError.UNSUPPORTED_NEW_VERSION,
                "Backup version v$version is newer than supported v$CURRENT_FORMAT_VERSION",
            )
        }
        val kdf = env.optString("kdf", "")
        val iterations = env.optInt("iterations", 0)
        if (kdf != KDF_NAME || iterations < 10_000 || iterations > 2_000_000) {
            throw BackupException(BackupError.CORRUPT_FILE, "Unsupported backup KDF parameters")
        }
        val b64 = Base64.getDecoder()
        val salt = runCatching { b64.decode(env.getString("saltB64")) }.getOrNull()
        val iv = runCatching { b64.decode(env.getString("ivB64")) }.getOrNull()
        val ct = runCatching { b64.decode(env.getString("cipherTextB64")) }.getOrNull()
        if (salt == null || salt.size < 8 || iv == null || iv.size != IV_BYTES || ct == null || ct.size < 16) {
            throw BackupException(BackupError.CORRUPT_FILE, "Corrupted encrypted payload")
        }

        val keyBytes = deriveKey(cleanPass, salt, iterations)
        val plainBytes = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val aad = "$FORMAT_TAG:v$version".toByteArray(StandardCharsets.UTF_8)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ct)
        } catch (_: AEADBadTagException) {
            throw BackupException(BackupError.WRONG_PASSPHRASE, "Incorrect passphrase or tampered backup")
        } catch (e: Exception) {
            throw BackupException(BackupError.CORRUPT_FILE, e.message ?: "Decryption failed")
        } finally {
            keyBytes.fill(0)
        }

        val plainObj = runCatching { JSONObject(String(plainBytes, StandardCharsets.UTF_8)) }.getOrNull()
            ?: throw BackupException(BackupError.CORRUPT_FILE, "Decrypted backup payload is unreadable")
        return decodePayload(plainObj)
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(KDF_NAME).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun encodePayload(p: BackupPayload): JSONObject {
        val subsArr = JSONArray()
        for (sub in p.privateSubs) {
            val cfgsArr = JSONArray()
            sub.cachedConfigs.take(500).forEach { cfgsArr.put(it) }
            subsArr.put(
                JSONObject()
                    .put("id", sub.id)
                    .put("name", sub.name)
                    .put("url", sub.url)
                    .put("uploadBytes", sub.uploadBytes)
                    .put("downloadBytes", sub.downloadBytes)
                    .put("totalBytes", sub.totalBytes)
                    .put("expireEpochSec", sub.expireEpochSec)
                    .put("lastRefreshedAt", sub.lastRefreshedAt)
                    .put("configCount", sub.configCount)
                    .put("cachedConfigs", cfgsArr)
                    .put("nameCustomized", sub.nameCustomized),
            )
        }
        val pinsArr = JSONArray()
        for (pin in p.pinnedNodes) {
            pinsArr.put(
                JSONObject()
                    .put("id", pin.id)
                    .put("rawConfig", pin.rawConfig)
                    .put("remark", pin.remark)
                    .put("protocol", pin.protocol)
                    .put("net", pin.net)
                    .put("country", pin.country)
                    .put("countryCode", pin.countryCode)
                    .put("exitIp", pin.exitIp)
                    .put("lastPingMs", pin.lastPingMs)
                    .put("pinnedAt", pin.pinnedAt),
            )
        }
        val s = p.settings
        val splitArr = JSONArray()
        s.splitTunnelPackages.forEach { splitArr.put(it) }
        val settingsObj = JSONObject()
            .put("concurrency", s.concurrency)
            .put("timeoutSec", s.timeoutSec)
            .put("autoIntervalMin", s.autoIntervalMin)
            .put("allowInsecureTls", s.allowInsecureTls)
            .put("skipPrivateHosts", s.skipPrivateHosts)
            .put("autoFailover", s.autoFailover)
            .put("vpnEngine", s.vpnEngine.name)
            .put("torTransport", s.torTransport.name)
            .put("torCustomBridges", s.torCustomBridges)
            .put("psiphonRegion", s.psiphonRegion)
            .put("routingMode", s.routingMode.name)
            .put("dnsPreset", s.dnsPreset.name)
            .put("customDohUrl", s.customDohUrl)
            .put("bypassDomains", s.bypassDomains)
            .put("vpnMtu", s.vpnMtu)
            .put("blockQuic", s.blockQuic)
            .put("tlsFragment", s.tlsFragment)
            .put("enableLocalProxy", s.enableLocalProxy)
            .put("idleDisconnectMin", s.idleDisconnectMin)
            .put("splitTunnelMode", s.splitTunnelMode.name)
            .put("splitTunnelPackages", splitArr)
            .put("themeMode", s.themeMode.name)
            .put("accentPreset", s.accentPreset.name)
            .put("language", s.language.name)
            .put("delayTestMode", s.delayTestMode.name)
            .put("delayTestType", s.delayTestType.name)
            .put("batchTestConcurrency", s.batchTestConcurrency)

        return JSONObject()
            .put("linksText", p.linksText)
            .put("privateSubs", subsArr)
            .put("pinnedNodes", pinsArr)
            .put("settings", settingsObj)
    }

    private fun decodePayload(obj: JSONObject): BackupPayload {
        val linksText = obj.optString("linksText", "")
        val subs = ArrayList<PrivateSub>()
        val subsArr = obj.optJSONArray("privateSubs") ?: JSONArray()
        for (i in 0 until subsArr.length()) {
            val o = subsArr.optJSONObject(i) ?: continue
            val url = o.optString("url", "").trim()
            if (url.isEmpty()) continue
            val cfgsArr = o.optJSONArray("cachedConfigs")
            val cfgs = if (cfgsArr != null) {
                List(cfgsArr.length()) { idx -> cfgsArr.optString(idx, "") }.filter { it.isNotBlank() }
            } else emptyList()
            subs.add(
                PrivateSub(
                    id = o.optString("id", java.util.UUID.randomUUID().toString()),
                    name = o.optString("name", ""),
                    url = url,
                    uploadBytes = o.optLong("uploadBytes", 0L).coerceAtLeast(0L),
                    downloadBytes = o.optLong("downloadBytes", 0L).coerceAtLeast(0L),
                    totalBytes = o.optLong("totalBytes", 0L).coerceAtLeast(0L),
                    expireEpochSec = o.optLong("expireEpochSec", 0L).coerceAtLeast(0L),
                    lastRefreshedAt = o.optString("lastRefreshedAt", ""),
                    configCount = o.optInt("configCount", cfgs.size).coerceAtLeast(0),
                    cachedConfigs = cfgs,
                    nameCustomized = o.optBoolean("nameCustomized", false),
                ),
            )
        }
        val pins = ArrayList<PinnedNode>()
        val pinsArr = obj.optJSONArray("pinnedNodes") ?: JSONArray()
        for (i in 0 until pinsArr.length()) {
            val o = pinsArr.optJSONObject(i) ?: continue
            val rawCfg = o.optString("rawConfig", "")
            val id = o.optString("id", "")
            if (rawCfg.isEmpty() || id.isEmpty()) continue
            pins.add(
                PinnedNode(
                    id = id,
                    rawConfig = rawCfg,
                    remark = o.optString("remark", ""),
                    protocol = o.optString("protocol", ""),
                    net = o.optString("net", ""),
                    country = o.optString("country", ""),
                    countryCode = o.optString("countryCode", ""),
                    exitIp = o.optString("exitIp", ""),
                    lastPingMs = o.optInt("lastPingMs", 0),
                    pinnedAt = o.optString("pinnedAt", ""),
                ),
            )
        }
        val sObj = obj.optJSONObject("settings") ?: JSONObject()
        val splitSet = LinkedHashSet<String>()
        val splitArr = sObj.optJSONArray("splitTunnelPackages") ?: JSONArray()
        for (i in 0 until splitArr.length()) {
            val pkg = splitArr.optString(i, "").trim()
            if (pkg.isNotEmpty()) splitSet.add(pkg)
        }
        val settings = ScanSettings(
            concurrency = sObj.optInt("concurrency", 100).coerceIn(20, 160),
            timeoutSec = sObj.optInt("timeoutSec", 3).coerceIn(2, 12),
            autoIntervalMin = sObj.optInt("autoIntervalMin", 0).coerceIn(0, 60),
            allowInsecureTls = sObj.optBoolean("allowInsecureTls", false),
            skipPrivateHosts = sObj.optBoolean("skipPrivateHosts", true),
            autoFailover = sObj.optBoolean("autoFailover", false),
            vpnEngine = enumOrDefault(sObj.optString("vpnEngine"), VpnEngine.XRAY),
            torTransport = enumOrDefault(sObj.optString("torTransport"), TorTransport.AUTO),
            torCustomBridges = sObj.optString("torCustomBridges", ""),
            psiphonRegion = sObj.optString("psiphonRegion", ""),
            routingMode = enumOrDefault(sObj.optString("routingMode"), RoutingMode.BYPASS_LAN),
            dnsPreset = enumOrDefault(sObj.optString("dnsPreset"), DnsPreset.CLOUDFLARE),
            customDohUrl = sObj.optString("customDohUrl", ""),
            bypassDomains = sObj.optString("bypassDomains", ""),
            vpnMtu = sObj.optInt("vpnMtu", 1400).coerceIn(1280, 1500),
            blockQuic = sObj.optBoolean("blockQuic", true),
            tlsFragment = sObj.optBoolean("tlsFragment", false),
            enableLocalProxy = sObj.optBoolean("enableLocalProxy", false),
            idleDisconnectMin = sObj.optInt("idleDisconnectMin", 0).coerceIn(0, 120),
            splitTunnelMode = enumOrDefault(sObj.optString("splitTunnelMode"), SplitTunnelMode.BYPASS),
            splitTunnelPackages = splitSet,
            themeMode = enumOrDefault(sObj.optString("themeMode"), ThemeMode.DARK),
            accentPreset = enumOrDefault(sObj.optString("accentPreset"), AccentPreset.MATERIAL_YOU),
            language = enumOrDefault(sObj.optString("language"), AppLanguage.FA),
            delayTestMode = enumOrDefault(sObj.optString("delayTestMode"), DelayTestMode.WARM),
            delayTestType = enumOrDefault(sObj.optString("delayTestType"), DelayTestType.HTTPS),
            batchTestConcurrency = sObj.optInt("batchTestConcurrency", 32),
        ).normalized()
        return BackupPayload(linksText, subs, pins, settings)
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String, fallback: T): T {
        return runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)
    }

    private val CONFIG_URI_RE = Regex("(?:vless|vmess|trojan|ss|hy2|hysteria2)://[^\\s<>\"'`]+", RegexOption.IGNORE_CASE)
    private val UUID_RE = Regex("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b")
    private val SECRET_KV_RE = Regex("(?i)\\b(token|session|password|passwd|secret|apikey|api_key|auth|bearer)\\s*[:=]\\s*[^\\s,;&\"']+")
    private val BEARER_RE = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._\\-]{8,}")
    private val EMAIL_RE = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val IPV4_RE = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?\\b")
    private val IPV6_RE = Regex("\\b(?:[0-9a-fA-F]{1,4}:){2,7}[0-9a-fA-F]{1,4}\\b")
    private val URL_QUERY_RE = Regex("(https?://[^\\s?#]+)\\?[^\\s#]+")
    private val HEX_TOKEN_RE = Regex("\\b[0-9a-fA-F]{32,}\\b")

    /** Redacts proxy configs, UUIDs, secrets/tokens, emails, query strings, and IP addresses for safe bug reports. */
    fun sanitizeLogMessage(raw: String): String {
        var out = raw
        out = CONFIG_URI_RE.replace(out, "[REDACTED_CONFIG]")
        out = URL_QUERY_RE.replace(out) { "${it.groupValues[1]}?[REDACTED_QUERY]" }
        out = BEARER_RE.replace(out, "Bearer [REDACTED_TOKEN]")
        out = SECRET_KV_RE.replace(out) { "${it.groupValues[1]}=[REDACTED_SECRET]" }
        out = EMAIL_RE.replace(out, "[REDACTED_EMAIL]")
        out = UUID_RE.replace(out, "[REDACTED_UUID]")
        out = HEX_TOKEN_RE.replace(out, "[REDACTED_TOKEN]")
        out = IPV6_RE.replace(out, "[REDACTED_IP]")
        out = IPV4_RE.replace(out, "[REDACTED_IP]")
        return out
    }

    fun formatSanitizedLogs(logs: List<LogEntry>, versionName: String, versionCode: Int): String {
        val sb = StringBuilder()
        sb.appendLine("# ArminNg Sanitized Bug Report")
        sb.appendLine("# Version: $versionName ($versionCode)")
        sb.appendLine("# Note: Config URIs, tokens, UUIDs, emails, and IP addresses are redacted.")
        sb.appendLine()
        for (entry in logs) {
            sb.append('[').append(entry.timestamp).append("] ")
            sb.append(entry.level.name).append(": ")
            sb.appendLine(sanitizeLogMessage(entry.message))
        }
        return sb.toString()
    }
}
