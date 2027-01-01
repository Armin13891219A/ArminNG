package app.subscanner.android.core

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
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

    /**
     * v1: links/subs/pins/settings. v2: adds importedFiles. v3: adds
     * telegramJson (Telegram bookmarks/pins/hidden/notify opt-ins/
     * settings, 1.5.4). Export writes the lowest version that carries
     * the payload so older builds can restore simpler backups.
     */
    const val CURRENT_FORMAT_VERSION = 3
    private const val FORMAT_VERSION_V1 = 1

    // Restore bounds: a crafted/corrupt backup must not be able to exhaust
    // memory or flood storage. Counts above these caps reject the backup;
    // oversized individual entries are skipped/truncated (see decodePayload).
    private const val MAX_ENVELOPE_CHARS = 24 * 1024 * 1024
    private const val MAX_LINKS_TEXT_CHARS = 1024 * 1024
    private const val MAX_PRIVATE_SUBS = 200
    private const val MAX_CACHED_CONFIGS_PER_SUB = 500
    private const val MAX_CONFIG_CHARS = 8192
    private const val MAX_PINNED_NODES = 1000
    private const val MAX_IMPORTED_FILES = 100
    private const val MAX_IMPORTED_FILE_CHARS = 2 * 1024 * 1024
    private const val MAX_IMPORTED_TOTAL_CHARS = 8 * 1024 * 1024
    private const val MAX_SPLIT_PACKAGES = 1000
    private const val MAX_TELEGRAM_JSON_CHARS = 4 * 1024 * 1024
    private const val MAX_SHORT_FIELD_CHARS = 512
    private const val MAX_URL_CHARS = 4096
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

    /** One locally imported config file, carried verbatim in the backup. */
    data class ImportedSourceBackup(
        val name: String,
        val configsText: String,
    )

    data class BackupPayload(
        val linksText: String,
        val privateSubs: List<PrivateSub>,
        val pinnedNodes: List<PinnedNode>,
        val settings: ScanSettings,
        val importedFiles: List<ImportedSourceBackup> = emptyList(),
        val telegramJson: String? = null,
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
        // Only claim v2 when the payload actually carries imported files,
        // so backups without them stay restorable by older (v1) builds.
        val formatVersion = when {
            !payload.telegramJson.isNullOrBlank() -> CURRENT_FORMAT_VERSION
            payload.importedFiles.isNotEmpty() -> 2
            else -> FORMAT_VERSION_V1
        }
        val plainJson = encodePayload(payload).toString().toByteArray(StandardCharsets.UTF_8)
        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val keyBytes = deriveKey(cleanPass, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val aad = "$FORMAT_TAG:v$formatVersion".toByteArray(StandardCharsets.UTF_8)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val cipherBytes = cipher.doFinal(plainJson)
        keyBytes.fill(0)

        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return JSONObject()
            .put("format", FORMAT_TAG)
            .put("formatVersion", formatVersion)
            .put("createdAt", fmt.format(Date()))
            .put("appVersionCode", appVersionCode)
            .put("appVersionName", appVersionName)
            .put("kdf", KDF_NAME)
            .put("iterations", iterations)
            .put("saltB64", Base64Compat.encode(salt))
            .put("ivB64", Base64Compat.encode(iv))
            .put("cipherTextB64", Base64Compat.encode(cipherBytes))
            .toString(2)
    }

    fun importEncrypted(envelopeText: String, passphrase: String): BackupPayload {
        val cleanPass = passphrase.trim()
        if (cleanPass.isEmpty()) {
            throw BackupException(BackupError.EMPTY_PASSPHRASE, "Passphrase cannot be empty")
        }
        if (envelopeText.length > MAX_ENVELOPE_CHARS) {
            throw BackupException(BackupError.CORRUPT_FILE, "Backup file is too large")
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
        val salt = runCatching { Base64Compat.decode(env.getString("saltB64")) }.getOrNull()
        val iv = runCatching { Base64Compat.decode(env.getString("ivB64")) }.getOrNull()
        val ct = runCatching { Base64Compat.decode(env.getString("cipherTextB64")) }.getOrNull()
        if (salt == null || salt.size < 8 || salt.size > 64 || iv == null || iv.size != IV_BYTES ||
            ct == null || ct.size < 16
        ) {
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
            .put("subAutoUpdateInterval", s.subAutoUpdateInterval.name)

        val importedArr = JSONArray()
        for (file in p.importedFiles.take(MAX_IMPORTED_FILES)) {
            importedArr.put(
                JSONObject()
                    .put("name", file.name)
                    .put("configsText", file.configsText),
            )
        }

        return JSONObject()
            .put("linksText", p.linksText)
            .put("privateSubs", subsArr)
            .put("pinnedNodes", pinsArr)
            .put("settings", settingsObj)
            .put("importedFiles", importedArr)
            .put("telegramJson", p.telegramJson?.take(MAX_TELEGRAM_JSON_CHARS) ?: "")
    }

    private fun corrupt(message: String): Nothing =
        throw BackupException(BackupError.CORRUPT_FILE, message)

    private fun decodePayload(obj: JSONObject): BackupPayload {
        val linksText = obj.optString("linksText", "")
        if (linksText.length > MAX_LINKS_TEXT_CHARS) corrupt("Backup linksText is too large")
        val subs = ArrayList<PrivateSub>()
        val subsArr = obj.optJSONArray("privateSubs") ?: JSONArray()
        if (subsArr.length() > MAX_PRIVATE_SUBS) corrupt("Too many subscriptions in backup")
        for (i in 0 until subsArr.length()) {
            val o = subsArr.optJSONObject(i) ?: continue
            val url = o.optString("url", "").trim()
            if (url.isEmpty() || url.length > MAX_URL_CHARS) continue
            val cfgsArr = o.optJSONArray("cachedConfigs")
            if (cfgsArr != null && cfgsArr.length() > MAX_CACHED_CONFIGS_PER_SUB) {
                corrupt("Too many cached configs in backup")
            }
            val cfgs = if (cfgsArr != null) {
                List(cfgsArr.length()) { idx -> cfgsArr.optString(idx, "") }
                    .filter { it.isNotBlank() && it.length <= MAX_CONFIG_CHARS }
            } else emptyList()
            subs.add(
                PrivateSub(
                    id = o.optString("id", java.util.UUID.randomUUID().toString())
                        .take(MAX_SHORT_FIELD_CHARS),
                    name = o.optString("name", "").take(MAX_SHORT_FIELD_CHARS),
                    url = url,
                    uploadBytes = o.optLong("uploadBytes", 0L).coerceAtLeast(0L),
                    downloadBytes = o.optLong("downloadBytes", 0L).coerceAtLeast(0L),
                    totalBytes = o.optLong("totalBytes", 0L).coerceAtLeast(0L),
                    expireEpochSec = o.optLong("expireEpochSec", 0L).coerceAtLeast(0L),
                    lastRefreshedAt = o.optString("lastRefreshedAt", "").take(MAX_SHORT_FIELD_CHARS),
                    configCount = o.optInt("configCount", cfgs.size).coerceIn(0, MAX_CACHED_CONFIGS_PER_SUB),
                    cachedConfigs = cfgs,
                    nameCustomized = o.optBoolean("nameCustomized", false),
                ),
            )
        }
        val pins = ArrayList<PinnedNode>()
        val pinsArr = obj.optJSONArray("pinnedNodes") ?: JSONArray()
        if (pinsArr.length() > MAX_PINNED_NODES) corrupt("Too many pinned nodes in backup")
        for (i in 0 until pinsArr.length()) {
            val o = pinsArr.optJSONObject(i) ?: continue
            val rawCfg = o.optString("rawConfig", "")
            val id = o.optString("id", "")
            if (rawCfg.isEmpty() || rawCfg.length > MAX_CONFIG_CHARS || id.isEmpty()) continue
            pins.add(
                PinnedNode(
                    id = id.take(MAX_SHORT_FIELD_CHARS),
                    rawConfig = rawCfg,
                    remark = o.optString("remark", "").take(MAX_SHORT_FIELD_CHARS),
                    protocol = o.optString("protocol", "").take(MAX_SHORT_FIELD_CHARS),
                    net = o.optString("net", "").take(MAX_SHORT_FIELD_CHARS),
                    country = o.optString("country", "").take(MAX_SHORT_FIELD_CHARS),
                    countryCode = o.optString("countryCode", "").take(MAX_SHORT_FIELD_CHARS),
                    exitIp = o.optString("exitIp", "").take(MAX_SHORT_FIELD_CHARS),
                    lastPingMs = o.optInt("lastPingMs", 0).coerceIn(0, 600_000),
                    pinnedAt = o.optString("pinnedAt", "").take(MAX_SHORT_FIELD_CHARS),
                ),
            )
        }
        // v2 field; absent in v1 backups -> empty list (backward compatible).
        val importedFiles = ArrayList<ImportedSourceBackup>()
        val importedArr = obj.optJSONArray("importedFiles") ?: JSONArray()
        if (importedArr.length() > MAX_IMPORTED_FILES) corrupt("Too many imported files in backup")
        var importedTotalChars = 0
        for (i in 0 until importedArr.length()) {
            val o = importedArr.optJSONObject(i) ?: continue
            val configsText = o.optString("configsText", "")
            if (configsText.isBlank() || configsText.length > MAX_IMPORTED_FILE_CHARS) continue
            importedTotalChars += configsText.length
            if (importedTotalChars > MAX_IMPORTED_TOTAL_CHARS) {
                corrupt("Imported files in backup are too large in total")
            }
            importedFiles.add(
                ImportedSourceBackup(
                    name = o.optString("name", "").trim()
                        .ifEmpty { "imported.txt" }.take(MAX_SHORT_FIELD_CHARS),
                    configsText = configsText,
                ),
            )
        }
        val sObj = obj.optJSONObject("settings") ?: JSONObject()
        val splitSet = LinkedHashSet<String>()
        val splitArr = sObj.optJSONArray("splitTunnelPackages") ?: JSONArray()
        if (splitArr.length() > MAX_SPLIT_PACKAGES) corrupt("Too many split-tunnel packages in backup")
        for (i in 0 until splitArr.length()) {
            val pkg = splitArr.optString(i, "").trim()
            if (pkg.isNotEmpty() && pkg.length <= MAX_SHORT_FIELD_CHARS) splitSet.add(pkg)
        }
        val settings = ScanSettings(
            concurrency = sObj.optInt("concurrency", 100).coerceIn(20, 160),
            timeoutSec = sObj.optInt("timeoutSec", 3).coerceIn(2, 12),
            autoIntervalMin = sObj.optInt("autoIntervalMin", 0).coerceIn(0, 60),
            allowInsecureTls = sObj.optBoolean("allowInsecureTls", false),
            skipPrivateHosts = sObj.optBoolean("skipPrivateHosts", true),
            autoFailover = sObj.optBoolean("autoFailover", false),
            vpnEngine = enumOrDefault(sObj.optString("vpnEngine"), VpnEngine.XRAY),
            routingMode = enumOrDefault(sObj.optString("routingMode"), RoutingMode.BYPASS_LAN),
            dnsPreset = enumOrDefault(sObj.optString("dnsPreset"), DnsPreset.CLOUDFLARE),
            customDohUrl = sObj.optString("customDohUrl", "").take(MAX_URL_CHARS),
            bypassDomains = sObj.optString("bypassDomains", "").take(MAX_LINKS_TEXT_CHARS / 16),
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
            subAutoUpdateInterval = enumOrDefault(sObj.optString("subAutoUpdateInterval"), SubAutoUpdateInterval.DAILY),
        ).normalized()
        val telegramJson = obj.optString("telegramJson")
            .take(MAX_TELEGRAM_JSON_CHARS).takeIf { it.isNotBlank() }
        return BackupPayload(
            linksText, subs, pins, settings, importedFiles, telegramJson,
        )
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String, fallback: T): T {
        return runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)
    }

    // Proxy/config URI schemes whose whole URI is a credential.
    private val CONFIG_URI_RE = Regex(
        "(?:vless|vmess|trojan|ss|ssr|hy2|hysteria2?|tuic|wireguard|wg|socks5?|naive\\+https?|anytls|shadowtls)://[^\\s<>\"'`]+",
        RegexOption.IGNORE_CASE,
    )
    private val UUID_RE = Regex("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b")
    private val SECRET_KV_RE = Regex(
        "(?i)\\b(token|access_token|refresh_token|session|password|passwd|secret|apikey|api_key|x-api-key|auth|bearer|cookie|private_key|preshared_key|psk)\\s*[:=]\\s*[^\\s,;&\"']+",
    )
    // Authorization: Basic/Bearer/Digest <credential> (header form, with colon).
    private val AUTH_HEADER_RE = Regex(
        "(?i)\\b(Authorization\\s*:\\s*)(?:Basic|Bearer|Digest|Negotiate)\\s+[^\\s,;\"']+",
    )
    private val BEARER_RE = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._\\-]{8,}")
    private val BASIC_RE = Regex("(?i)\\bBasic\\s+[A-Za-z0-9+/=]{8,}")
    private val JWT_RE = Regex("\\beyJ[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{4,}\\b")
    private val EMAIL_RE = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val IPV4_RE = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?\\b")
    private val IPV6_RE = Regex("\\b(?:[0-9a-fA-F]{1,4}:){2,7}[0-9a-fA-F]{1,4}\\b")
    // scheme://userinfo@host -> scheme://[REDACTED]@host (any scheme).
    private val URL_USERINFO_RE = Regex("(?i)\\b([a-z][a-z0-9+.\\-]*://)[^\\s/@:]+(?::[^\\s/@]*)?@")
    // scheme://host/path...?query#frag -> scheme://host/[REDACTED_PATH]
    // Subscription tokens live in the path tail, not just the query, so the
    // whole path (plus query/fragment) goes; only scheme + host remain.
    private val URL_PATH_RE = Regex("(?i)\\b([a-z][a-z0-9+.\\-]*://[^\\s/?#]+)/[^\\s\"'<>]*")
    private val HEX_TOKEN_RE = Regex("\\b[0-9a-fA-F]{32,}\\b")

    /** Redacts proxy configs, UUIDs, secrets/tokens, emails, URL userinfo/path/query, and IP addresses for safe bug reports. */
    fun sanitizeLogMessage(raw: String): String {
        var out = raw
        out = CONFIG_URI_RE.replace(out, "[REDACTED_CONFIG]")
        out = AUTH_HEADER_RE.replace(out) { "${it.groupValues[1]}[REDACTED]" }
        out = URL_USERINFO_RE.replace(out) { "${it.groupValues[1]}[REDACTED]@" }
        out = URL_PATH_RE.replace(out) { "${it.groupValues[1]}/[REDACTED_PATH]" }
        out = JWT_RE.replace(out, "[REDACTED_TOKEN]")
        out = BEARER_RE.replace(out, "Bearer [REDACTED_TOKEN]")
        out = BASIC_RE.replace(out, "Basic [REDACTED_TOKEN]")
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
