package app.subscanner.android.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class DeltaArtifact(
    val fromVersionCode: Int,
    val baseSha256: String,
    val baseSignerSha256: String = "",
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
)

data class ApkArtifact(
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    val deltas: List<DeltaArtifact> = emptyList(),
)

data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val releaseNotes: String,
    val releaseUrl: String,
    val apks: Map<String, ApkArtifact>,
    val signerSha256: String = "",
)

sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data class UpToDate(val versionName: String) : UpdateUiState()
    data class Available(
        val manifest: UpdateManifest,
        val abi: String,
        val artifact: ApkArtifact,
        val delta: DeltaArtifact? = null,
    ) : UpdateUiState()
    data class Downloading(
        val manifest: UpdateManifest,
        val abi: String,
        val artifact: ApkArtifact,
        val isDelta: Boolean,
        val progress: Float,
        val bytesRead: Long,
        val totalBytes: Long,
    ) : UpdateUiState()
    data class Verifying(
        val manifest: UpdateManifest,
        val abi: String,
        val artifact: ApkArtifact,
        val isDelta: Boolean,
    ) : UpdateUiState()
    data class ReadyToInstall(
        val manifest: UpdateManifest,
        val abi: String,
        val artifact: ApkArtifact,
        val apkFile: File,
        val needsUnknownSources: Boolean = false,
    ) : UpdateUiState()
    data class Failed(
        val message: String,
        val manifest: UpdateManifest? = null,
        val abi: String? = null,
        val artifact: ApkArtifact? = null,
        val delta: DeltaArtifact? = null,
    ) : UpdateUiState()
}

object AppUpdater {

    const val GITHUB_REPO = "Armin13891219A/ArminNG"
    const val RELEASES_URL = "https://github.com/$GITHUB_REPO/releases"
    const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"
    const val MANIFEST_ASSET_NAME = "version-release.json"

    /** Pinned official release APK certificate SHA-256 fingerprint (hard-checked before install in release builds). */
    const val PINNED_RELEASE_SIGNER_SHA256 = "7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317"

    /** Pinned Ed25519 public key (raw 32-byte hex) for verifying signed update manifests. */
    const val MANIFEST_ED25519_PUBKEY_HEX = "cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1"

    private val ALLOWED_HOSTS = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val MAX_RELEASE_JSON_BYTES = 1024 * 1024
    private const val MAX_APK_BYTES = 120L * 1024L * 1024L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Redirects are followed manually (executeFollowingRedirects) so every
    // hop can be checked against ALLOWED_HOSTS; OkHttp's automatic following
    // would happily leave the allowlist (and downgrade https -> http).
    private val manifestClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private const val MAX_REDIRECT_HOPS = 5

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    fun isNewerVersion(remoteCode: Int, localCode: Int): Boolean = remoteCode > localCode

    fun isAllowedUpdateUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return scheme == "https" && host in ALLOWED_HOSTS
    }


    /**
     * Structural/security validation of a parsed manifest. Returns null when
     * valid, else a rejection reason. Enforces 64-hex SHA-256 values and,
     * when [requirePinnedSigner] (release builds), that the manifest signer
     * is exactly the pinned release certificate. [allowEmptyApkSha] exists
     * only for the debug-only unsigned fallback manifest, which has no hashes.
     */
    fun validateManifest(
        manifest: UpdateManifest,
        requirePinnedSigner: Boolean,
        allowEmptyApkSha: Boolean = false,
    ): String? {
        if (manifest.apks.isEmpty()) return "Update manifest has no APK artifacts"
        if (requirePinnedSigner) {
            if (!manifest.signerSha256.equals(PINNED_RELEASE_SIGNER_SHA256, ignoreCase = true)) {
                return "Update manifest signer does not match the pinned release key"
            }
        } else if (manifest.signerSha256.isNotBlank() &&
            !SignerInfo.isValidSha256Hex(manifest.signerSha256)
        ) {
            return "Update manifest signer fingerprint is malformed"
        }
        for ((abi, artifact) in manifest.apks) {
            if (!isAllowedUpdateUrl(artifact.url)) {
                return "Update manifest APK URL for $abi is not allowlisted"
            }
            if (!(allowEmptyApkSha && artifact.sha256.isEmpty()) &&
                !SignerInfo.isValidSha256Hex(artifact.sha256)
            ) {
                return "Update manifest APK SHA-256 for $abi is malformed"
            }
            if (artifact.sizeBytes < 0L) return "Update manifest APK size for $abi is invalid"
            for (delta in artifact.deltas) {
                if (!isAllowedUpdateUrl(delta.url) ||
                    !SignerInfo.isValidSha256Hex(delta.baseSha256) ||
                    !SignerInfo.isValidSha256Hex(delta.sha256) ||
                    (delta.baseSignerSha256.isNotBlank() &&
                        !SignerInfo.isValidSha256Hex(delta.baseSignerSha256))
                ) {
                    return "Update manifest delta for $abi is malformed"
                }
            }
        }
        return null
    }

    /**
     * Tag binding: the GitHub release tag must be exactly "v" + the signed
     * manifest's versionName, so a manifest signed for one release cannot be
     * replayed under another release's tag/assets.
     */
    fun isTagBoundToManifest(tagName: String, manifest: UpdateManifest): Boolean =
        tagName.trim() == "v" + manifest.versionName.trim()

    /**
     * Verifies an Ed25519-signed manifest envelope (`format = "subscanner-signed-manifest"`,
     * `payloadB64`, `signatureEd25519`) against [pubKeyHex] before parsing the manifest.
     */
    fun parseAndVerifySignedManifest(
        envelopeJsonText: String,
        pubKeyHex: String = MANIFEST_ED25519_PUBKEY_HEX,
    ): UpdateManifest? {
        return runCatching {
            val env = JSONObject(envelopeJsonText.trim())
            if (env.optString("format", "") != "subscanner-signed-manifest") return null
            val payloadB64 = env.optString("payloadB64", "").trim()
            val sigB64 = env.optString("signatureEd25519", "").trim()
            if (payloadB64.isEmpty() || sigB64.isEmpty()) return null
            val payloadBytes = java.util.Base64.getDecoder().decode(payloadB64)
            if (!Ed25519Verifier.verifyHexKeyBase64Sig(pubKeyHex, payloadBytes, sigB64)) {
                return null
            }
            val parsed = parseManifest(String(payloadBytes, Charsets.UTF_8)) ?: return null
            // A valid signature over a malformed/wrong-signer manifest is
            // still a rejection: 64-hex hashes + pinned signer required.
            if (validateManifest(parsed, requirePinnedSigner = true) != null) return null
            parsed
        }.getOrNull()
    }

    fun parseManifest(jsonText: String): UpdateManifest? {
        return runCatching {
            val obj = JSONObject(jsonText)
            val versionCode = obj.optInt("versionCode", -1)
            val versionName = obj.optString("versionName", "").trim()
            if (versionCode <= 0 || versionName.isEmpty()) return null
            val releaseNotes = obj.optString("releaseNotes", "").trim()
            val signerSha256 = obj.optString("signerSha256", "").trim().lowercase()
            val releaseUrl = obj.optString("releaseUrl", RELEASES_URL).trim()
                .takeIf { isAllowedUpdateUrl(it) } ?: RELEASES_URL
            val apksObj = obj.optJSONObject("apks") ?: return null
            val apks = LinkedHashMap<String, ApkArtifact>()
            val keys = apksObj.keys()
            while (keys.hasNext()) {
                val abi = keys.next()
                val item = apksObj.optJSONObject(abi) ?: continue
                val url = item.optString("url", "").trim()
                val sha256 = item.optString("sha256", "").trim().lowercase()
                val sizeBytes = item.optLong("sizeBytes", 0L).coerceAtLeast(0L)
                val resolvedUrl = url.takeIf { isAllowedUpdateUrl(it) } ?: continue

                val deltas = ArrayList<DeltaArtifact>()
                val dArr = item.optJSONArray("deltas")
                if (dArr != null) {
                    for (i in 0 until dArr.length()) {
                        val dObj = dArr.optJSONObject(i) ?: continue
                        val fromCode = dObj.optInt("fromVersionCode", -1)
                        val baseSha = dObj.optString("baseSha256", "").trim().lowercase()
                        val baseSignerSha = dObj.optString("baseSignerSha256", "").trim().lowercase()
                        val dUrl = dObj.optString("url", "").trim()
                        val dSha = dObj.optString("sha256", "").trim().lowercase()
                        val dSize = dObj.optLong("sizeBytes", 0L).coerceAtLeast(0L)
                        val resolvedDeltaUrl = dUrl.takeIf { isAllowedUpdateUrl(it) } ?: continue
                        if (fromCode > 0 && SignerInfo.isValidSha256Hex(baseSha) &&
                            SignerInfo.isValidSha256Hex(dSha) &&
                            (baseSignerSha.isEmpty() || SignerInfo.isValidSha256Hex(baseSignerSha))
                        ) {
                            deltas.add(
                                DeltaArtifact(
                                    fromVersionCode = fromCode,
                                    baseSha256 = baseSha,
                                    baseSignerSha256 = baseSignerSha,
                                    url = resolvedDeltaUrl,
                                    sha256 = dSha,
                                    sizeBytes = dSize,
                                ),
                            )
                        }
                    }
                }

                apks[abi] = ApkArtifact(
                    url = resolvedUrl,
                    sha256 = sha256,
                    sizeBytes = sizeBytes,
                    deltas = deltas,
                )
            }
            if (apks.isEmpty()) return null
            UpdateManifest(
                versionCode = versionCode,
                versionName = versionName,
                releaseNotes = releaseNotes,
                releaseUrl = releaseUrl,
                apks = apks,
                signerSha256 = signerSha256,
            )
        }.getOrNull()
    }

    fun selectArtifact(
        manifest: UpdateManifest,
        supportedAbis: Array<String>,
    ): Pair<String, ApkArtifact>? {
        for (abi in supportedAbis) {
            manifest.apks[abi]?.let { return abi to it }
        }
        // No ABI match: never offer another ABI's APK (it cannot install/run
        // correctly); the caller reports "no compatible APK".
        return null
    }

    /**
     * Selects a delta ONLY when base versionCode, base APK SHA-256, AND signer fingerprint all match.
     * Prevents cross-key deltas (e.g. debug -> release migration must use full install + backup restore).
     */
    fun selectMatchingDelta(
        artifact: ApkArtifact,
        installedVersionCode: Int,
        installedBaseSha256: String?,
        installedSignerSha256: String? = null,
        manifestSignerSha256: String = "",
    ): DeltaArtifact? {
        if (installedBaseSha256.isNullOrBlank()) return null
        // Fail closed on signer identity: a delta is only usable when the
        // installed signer, the manifest signer, and the delta's declared
        // base signer are all present and identical. Blank anywhere means
        // "unknown signer" -> full APK, never a delta.
        if (installedSignerSha256.isNullOrBlank() || manifestSignerSha256.isBlank()) return null
        if (!installedSignerSha256.equals(manifestSignerSha256, ignoreCase = true)) {
            return null
        }
        return artifact.deltas.firstOrNull { d ->
            val signerOk = d.baseSignerSha256.isNotBlank() &&
                d.baseSignerSha256.equals(installedSignerSha256, ignoreCase = true)
            signerOk &&
                d.fromVersionCode == installedVersionCode &&
                d.baseSha256.equals(installedBaseSha256.trim(), ignoreCase = true) &&
                (artifact.sizeBytes <= 0L || d.sizeBytes < artifact.sizeBytes)
        }
    }


    /** Compares dotted version names ("1.1.9" > "1.1.8"); non-numeric suffixes ignored. */
    fun compareVersionNames(a: String, b: String): Int {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V")
            .split('.').map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val pa = parts(a); val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = (pa.getOrNull(i) ?: 0) - (pb.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        return 0
    }

    data class GitHubRelease(
        val tagName: String,
        val versionName: String,
        val releaseUrl: String,
        val notes: String,
        val manifestAssetUrl: String?,
        val fallbackManifest: UpdateManifest?,
    )

    /**
     * Parses api.github.com releases/latest JSON. Finds the signed manifest asset;
     * also builds a fallback manifest (versionCode = -1, full APK only, signer pin
     * still hard-checked before install) from APK assets when no manifest is attached.
     */
    fun parseGitHubRelease(jsonText: String): GitHubRelease? {
        return runCatching {
            val obj = JSONObject(jsonText)
            val tag = obj.optString("tag_name", "").trim()
            if (tag.isEmpty()) return null
            val versionName = tag.removePrefix("v").removePrefix("V")
            val releaseUrl = obj.optString("html_url", RELEASES_URL).trim()
                .takeIf { isAllowedUpdateUrl(it) } ?: RELEASES_URL
            val notes = obj.optString("body", "").trim()
            var manifestUrl: String? = null
            val apks = LinkedHashMap<String, ApkArtifact>()
            val assets = obj.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "").trim()
                    val url = a.optString("browser_download_url", "").trim()
                    if (!isAllowedUpdateUrl(url)) continue
                    val size = a.optLong("size", 0L).coerceAtLeast(0L)
                    when {
                        name == MANIFEST_ASSET_NAME -> manifestUrl = url
                        name.endsWith(".apk", ignoreCase = true) && name.contains("arm64-v8a") ->
                            apks["arm64-v8a"] = ApkArtifact(url = url, sha256 = "", sizeBytes = size)
                        name.endsWith(".apk", ignoreCase = true) && name.contains("armeabi-v7a") ->
                            apks["armeabi-v7a"] = ApkArtifact(url = url, sha256 = "", sizeBytes = size)
                    }
                }
            }
            val fallback = if (apks.isEmpty()) null else UpdateManifest(
                versionCode = -1,
                versionName = versionName,
                releaseNotes = notes,
                releaseUrl = releaseUrl,
                apks = apks,
                signerSha256 = PINNED_RELEASE_SIGNER_SHA256,
            )
            GitHubRelease(tag, versionName, releaseUrl, notes, manifestUrl, fallback)
        }.getOrNull()
    }

    fun checkForUpdate(
        context: Context,
        currentVersionCode: Int,
        currentVersionName: String,
    ) {
        if (_state.value is UpdateUiState.Downloading || _state.value is UpdateUiState.Verifying) return
        val appCtx = context.applicationContext
        activeJob?.cancel()
        _state.value = UpdateUiState.Checking
        activeJob = scope.launch {
            try {
                // Returns body text, or null + a concrete error (HTTP status
                // surfaced, never a generic "timeout" for an HTTP failure).
                suspend fun fetchText(url: String, maxBytes: Int): Pair<String?, String?> {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "ArminNg/$currentVersionName")
                        .header("Accept", "application/vnd.github+json")
                        .header("Cache-Control", "no-cache")
                        .build()
                    val (resp, error) = executeFollowingRedirects(manifestClient, req)
                    if (resp == null) return null to (error ?: "Network error")
                    return resp.use { r ->
                        when {
                            !r.isSuccessful -> null to "HTTP ${r.code} from ${r.request.url.host}"
                            else -> {
                                val body = readLimitedString(r, maxBytes)
                                if (body == null) {
                                    null to "Response from ${r.request.url.host} exceeds size cap"
                                } else {
                                    body to null
                                }
                            }
                        }
                    }
                }
                val (releaseJson, releaseError) =
                    fetchText(LATEST_RELEASE_API_URL, MAX_RELEASE_JSON_BYTES)
                if (releaseJson == null) {
                    _state.value = UpdateUiState.Failed(
                        "Could not fetch latest release: ${releaseError ?: "network unreachable"}",
                    )
                    return@launch
                }
                val release = parseGitHubRelease(releaseJson)
                if (release == null) {
                    _state.value = UpdateUiState.Failed("Invalid GitHub release data")
                    return@launch
                }
                val isDebug = app.subscanner.android.BuildConfig.DEBUG
                var manifest: UpdateManifest? = null
                var usedUnsignedFallback = false
                if (release.manifestAssetUrl != null) {
                    // A manifest asset exists: fetch/verify failure is a hard
                    // error. Never fall back to the unsigned APK-asset list.
                    val (bodyText, fetchError) =
                        fetchText(release.manifestAssetUrl, MAX_MANIFEST_BYTES)
                    if (bodyText == null) {
                        _state.value = UpdateUiState.Failed(
                            "Could not fetch signed update manifest: ${fetchError ?: "network unreachable"}",
                        )
                        return@launch
                    }
                    manifest = if (!isDebug) {
                        parseAndVerifySignedManifest(bodyText)
                    } else {
                        // Debug builds may use an unsigned manifest asset for
                        // local testing, but still never the asset fallback.
                        parseAndVerifySignedManifest(bodyText) ?: parseManifest(bodyText)
                    }
                    if (manifest == null) {
                        _state.value = UpdateUiState.Failed(
                            "Manifest signature verification failed (Ed25519)",
                        )
                        return@launch
                    }
                } else if (!isDebug) {
                    // No signed manifest at all: fail closed in release.
                    _state.value = UpdateUiState.Failed(
                        "Latest release has no signed update manifest; refusing unsigned update",
                    )
                    return@launch
                } else {
                    manifest = release.fallbackManifest
                    usedUnsignedFallback = manifest != null
                }
                if (manifest == null) {
                    _state.value = UpdateUiState.Failed("No compatible APK found in latest GitHub release")
                    return@launch
                }
                if (!isTagBoundToManifest(release.tagName, manifest)) {
                    _state.value = UpdateUiState.Failed(
                        "Release tag ${release.tagName} does not match signed manifest version ${manifest.versionName}",
                    )
                    return@launch
                }
                val validationError = validateManifest(
                    manifest,
                    requirePinnedSigner = !isDebug,
                    allowEmptyApkSha = usedUnsignedFallback,
                )
                if (validationError != null) {
                    _state.value = UpdateUiState.Failed(validationError)
                    return@launch
                }
                val newer = if (manifest.versionCode > 0) {
                    isNewerVersion(manifest.versionCode, currentVersionCode)
                } else {
                    compareVersionNames(manifest.versionName, currentVersionName) > 0
                }
                if (!newer) {
                    _state.value = UpdateUiState.UpToDate(currentVersionName)
                    return@launch
                }
                val chosen = selectArtifact(manifest, Build.SUPPORTED_ABIS ?: emptyArray())
                if (chosen == null) {
                    _state.value = UpdateUiState.Failed("No compatible APK found for this device")
                    return@launch
                }
                val installedSha = runCatching {
                    DeltaPatcher.sha256Hex(File(appCtx.applicationInfo.sourceDir))
                }.getOrNull()
                val installedSigner = SignerInfo.getInstalledSignerSha256(appCtx)
                val matchedDelta = selectMatchingDelta(
                    artifact = chosen.second,
                    installedVersionCode = currentVersionCode,
                    installedBaseSha256 = installedSha,
                    installedSignerSha256 = installedSigner,
                    manifestSignerSha256 = manifest.signerSha256,
                )

                _state.value = UpdateUiState.Available(
                    manifest = manifest,
                    abi = chosen.first,
                    artifact = chosen.second,
                    delta = matchedDelta,
                )
            } catch (_: CancellationException) {
                // Ignored cleanly
            } catch (e: Exception) {
                _state.value = UpdateUiState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun downloadAndInstall(context: Context) {
        val current = _state.value
        val appCtx = context.applicationContext

        if (current is UpdateUiState.ReadyToInstall && current.apkFile.exists()) {
            val result = launchInstaller(context, current.apkFile)
            _state.value = when (result) {
                InstallLaunchResult.Launched -> current.copy(needsUnknownSources = false)
                InstallLaunchResult.NeedsUnknownSources -> current.copy(needsUnknownSources = true)
                is InstallLaunchResult.Error -> UpdateUiState.Failed(
                    result.message,
                    current.manifest,
                    current.abi,
                    current.artifact,
                )
            }
            return
        }

        val manifest: UpdateManifest
        val abi: String
        val artifact: ApkArtifact
        val delta: DeltaArtifact?
        when (current) {
            is UpdateUiState.Available -> {
                manifest = current.manifest
                abi = current.abi
                artifact = current.artifact
                delta = current.delta
            }
            is UpdateUiState.Failed -> {
                manifest = current.manifest ?: return
                abi = current.abi ?: return
                artifact = current.artifact ?: return
                delta = current.delta
            }
            else -> return
        }

        activeJob?.cancel()
        activeJob = scope.launch {
            val updatesDir = File(appCtx.filesDir, "updates").apply { mkdirs() }
            updatesDir.listFiles()?.forEach { runCatching { it.delete() } }
            val safeVer = manifest.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val finalFile = File(updatesDir, "SubScanner-v$safeVer.apk")
            val partFile = File(updatesDir, "pending.part")
            val installedCode = runCatching {
                val pInfo = appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pInfo.longVersionCode else {
                    @Suppress("DEPRECATION")
                    pInfo.versionCode.toLong()
                }
            }.getOrDefault(app.subscanner.android.BuildConfig.VERSION_CODE.toLong())

            try {
                // Attempt tiny delta patch first when available and signer matches; fall back to full APK on patch mismatch.
                var builtFromDelta = false
                if (delta != null) {
                    val patchUrl = delta.url
                    val patchOk = downloadFileWithProgress(
                        url = patchUrl,
                        dest = partFile,
                        expectedSize = delta.sizeBytes,
                        expectedSha256 = delta.sha256,
                        manifest = manifest,
                        abi = abi,
                        artifact = artifact,
                        isDelta = true,
                    )
                    if (patchOk) {
                        _state.value = UpdateUiState.Verifying(manifest, abi, artifact, isDelta = true)
                        val patched = runCatching {
                            DeltaPatcher.applyPatch(
                                baseFile = File(appCtx.applicationInfo.sourceDir),
                                patchFile = partFile,
                                outputFile = finalFile,
                                expectedBaseSha256 = delta.baseSha256,
                                expectedTargetSha256 = artifact.sha256,
                            )
                        }.isSuccess
                        partFile.delete()
                        if (patched && verifyApkArchive(appCtx, finalFile, manifest.versionCode, installedCode) == null) {
                            builtFromDelta = true
                        } else {
                            finalFile.delete()
                        }
                    } else {
                        partFile.delete()
                    }
                }

                if (!builtFromDelta) {
                    val fullUrl = artifact.url.takeIf { isAllowedUpdateUrl(it) }
                        ?: run {
                            _state.value = UpdateUiState.Failed("Invalid download URL", manifest, abi, artifact, delta)
                            return@launch
                        }
                    val fullOk = downloadFileWithProgress(
                        url = fullUrl,
                        dest = partFile,
                        expectedSize = artifact.sizeBytes,
                        expectedSha256 = artifact.sha256,
                        manifest = manifest,
                        abi = abi,
                        artifact = artifact,
                        isDelta = false,
                    )
                    if (!fullOk) {
                        partFile.delete()
                        return@launch
                    }
                    _state.value = UpdateUiState.Verifying(manifest, abi, artifact, isDelta = false)

                    val magicOk = partFile.inputStream().use { inp ->
                        val hdr = ByteArray(4)
                        inp.read(hdr) == 4 && hdr[0] == 0x50.toByte() && hdr[1] == 0x4B.toByte() &&
                            hdr[2] == 0x03.toByte() && hdr[3] == 0x04.toByte()
                    }
                    if (!magicOk) {
                        partFile.delete()
                        _state.value = UpdateUiState.Failed("Downloaded file is not a valid APK", manifest, abi, artifact, delta)
                        return@launch
                    }
                    val verifyErr = verifyApkArchive(appCtx, partFile, manifest.versionCode, installedCode)
                    if (verifyErr != null) {
                        partFile.delete()
                        // Hard stop — never allow launching installer on signer/version mismatch!
                        _state.value = UpdateUiState.Failed(verifyErr)
                        return@launch
                    }
                    if (!partFile.renameTo(finalFile)) {
                        partFile.copyTo(finalFile, overwrite = true)
                        partFile.delete()
                    }
                }

                val launch = launchInstaller(appCtx, finalFile)
                _state.value = when (launch) {
                    InstallLaunchResult.Launched -> UpdateUiState.ReadyToInstall(manifest, abi, artifact, finalFile, needsUnknownSources = false)
                    InstallLaunchResult.NeedsUnknownSources -> UpdateUiState.ReadyToInstall(manifest, abi, artifact, finalFile, needsUnknownSources = true)
                    is InstallLaunchResult.Error -> UpdateUiState.Failed(launch.message, manifest, abi, artifact, delta)
                }
            } catch (_: CancellationException) {
                partFile.delete()
                finalFile.delete()
            } catch (e: Exception) {
                partFile.delete()
                finalFile.delete()
                _state.value = UpdateUiState.Failed(e.message ?: e.javaClass.simpleName, manifest, abi, artifact, delta)
            }
        }
    }

    private suspend fun downloadFileWithProgress(
        url: String,
        dest: File,
        expectedSize: Long,
        expectedSha256: String,
        manifest: UpdateManifest,
        abi: String,
        artifact: ApkArtifact,
        isDelta: Boolean,
    ): Boolean {
        _state.value = UpdateUiState.Downloading(manifest, abi, artifact, isDelta, 0f, 0L, expectedSize)
        val (resp, fetchError) = executeFollowingRedirects(
            downloadClient,
            Request.Builder().url(url).header("User-Agent", "SubScannerAndroid").build(),
        )
        if (resp == null) {
            if (!isDelta) {
                _state.value = UpdateUiState.Failed(
                    "Download failed: ${fetchError ?: "network unreachable"}",
                    manifest, abi, artifact,
                )
            }
            return false
        }

        val digest = MessageDigest.getInstance("SHA-256")
        var bytesRead = 0L
        resp.use { r ->
            if (!r.isSuccessful) {
                if (!isDelta) {
                    _state.value = UpdateUiState.Failed(
                        "Download failed: HTTP ${r.code} from ${r.request.url.host}",
                        manifest, abi, artifact,
                    )
                }
                return false
            }
            val body = r.body ?: run {
                if (!isDelta) _state.value = UpdateUiState.Failed("Empty response", manifest, abi, artifact)
                return false
            }
            val total = body.contentLength().takeIf { it > 0 } ?: expectedSize
            var lastEmitMs = 0L
            body.byteStream().use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        bytesRead += read
                        if (bytesRead > MAX_APK_BYTES) {
                            throw IOException("Update exceeds safety size cap")
                        }
                        out.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs > 100 || (total > 0 && bytesRead >= total)) {
                            lastEmitMs = now
                            val prog = if (total > 0) (bytesRead.toFloat() / total).coerceIn(0f, 1f) else 0f
                            _state.value = UpdateUiState.Downloading(manifest, abi, artifact, isDelta, prog, bytesRead, total)
                        }
                    }
                }
            }
        }

        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (expectedSha256.isNotEmpty() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
            if (!isDelta) _state.value = UpdateUiState.Failed("SHA-256 verification failed", manifest, abi, artifact)
            return false
        }
        return true
    }

    /**
     * Returns null when valid, or a non-null rejection reason (hard stop before installer).
     * Enforces: matching packageName, versionCode STRICTLY greater than installed, AND
     * pinned release signing certificate SHA-256 match on release builds.
     */
    private fun verifyApkArchive(
        appCtx: Context,
        apkFile: File,
        expectedVersionCode: Int,
        installedVersionCode: Long,
    ): String? {
        val info = appCtx.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
            ?: return "Invalid APK package metadata"
        val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        if (info.packageName != appCtx.packageName) {
            return "Package name mismatch"
        }
        if (archiveCode <= installedVersionCode ||
            (expectedVersionCode > 0 && archiveCode != expectedVersionCode.toLong())
        ) {
            return "Update versionCode ($archiveCode) must be strictly greater than installed ($installedVersionCode)"
        }
        val archiveSigner = SignerInfo.getArchiveSignerSha256(appCtx, apkFile)
            ?: return "Cannot read APK signing certificate"
        if (!app.subscanner.android.BuildConfig.DEBUG) {
            if (!archiveSigner.equals(PINNED_RELEASE_SIGNER_SHA256, ignoreCase = true)) {
                return "REJECTED: APK signer fingerprint does not match pinned official release key"
            }
        }
        return null
    }

    private sealed class InstallLaunchResult {
        data object Launched : InstallLaunchResult()
        data object NeedsUnknownSources : InstallLaunchResult()
        data class Error(val message: String) : InstallLaunchResult()
    }

    private fun launchInstaller(context: Context, apkFile: File): InstallLaunchResult {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(permIntent)
                return InstallLaunchResult.NeedsUnknownSources
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            InstallLaunchResult.Launched
        } catch (e: Exception) {
            InstallLaunchResult.Error(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Reads at most [maxBytes]; returns null if the body is larger (no silent truncation). */
    private fun readLimitedString(resp: Response, maxBytes: Int): String? {
        val stream = resp.body?.byteStream() ?: return ""
        val buf = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = stream.read(buf, 0, minOf(buf.size, maxBytes + 1 - total))
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /**
     * Executes [initialRequest] following redirects manually: at most
     * [MAX_REDIRECT_HOPS] hops, and every hop target must stay https on an
     * allowlisted host. Returns the final response, or null + a concrete
     * error message (network failure, blocked redirect, too many hops).
     * The caller owns/closes a non-null response.
     */
    private suspend fun executeFollowingRedirects(
        client: OkHttpClient,
        initialRequest: Request,
    ): Pair<Response?, String?> {
        var request = initialRequest
        var hops = 0
        while (true) {
            val (resp, error) = executeCancellable(client, request)
            if (resp == null) return null to error
            if (resp.code !in 300..399) return resp to null
            val location = resp.header("Location")?.trim()
            resp.close()
            if (location.isNullOrEmpty()) {
                return null to "HTTP ${resp.code} redirect without Location from ${request.url.host}"
            }
            if (++hops > MAX_REDIRECT_HOPS) {
                return null to "Too many redirects (>${MAX_REDIRECT_HOPS})"
            }
            val nextUrl = request.url.resolve(location)
                ?: return null to "Invalid redirect Location from ${request.url.host}"
            if (!isAllowedUpdateUrl(nextUrl.toString())) {
                return null to "Blocked redirect to non-allowlisted host ${nextUrl.host}"
            }
            request = request.newBuilder().url(nextUrl).build()
        }
    }

    private suspend fun executeCancellable(
        client: OkHttpClient,
        req: Request,
    ): Pair<Response?, String?> =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resume(null to (e.message ?: e.javaClass.simpleName))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response to null) else response.close()
                }
            })
        }
}
