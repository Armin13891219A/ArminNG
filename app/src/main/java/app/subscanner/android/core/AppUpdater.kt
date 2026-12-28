package app.subscanner.android.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/** Transport an update manifest/file actually came from. Drive is only a
 * mirror of the same signed manifest/files; verification is identical. */
enum class UpdateSource { GITHUB, DRIVE }

data class DeltaArtifact(
    val fromVersionCode: Int,
    val baseSha256: String,
    val baseSignerSha256: String = "",
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    /** Optional signed Google Drive mirror URL for the same delta file. */
    val driveUrl: String? = null,
)

data class ApkArtifact(
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    val deltas: List<DeltaArtifact> = emptyList(),
    /** Optional signed Google Drive mirror URL for the same APK file. */
    val driveUrl: String? = null,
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
    /** [source] flips to DRIVE once the Drive mirror check has started. */
    data class Checking(val source: UpdateSource = UpdateSource.GITHUB) : UpdateUiState()
    data class UpToDate(
        val versionName: String,
        val source: UpdateSource = UpdateSource.GITHUB,
    ) : UpdateUiState()
    data class Available(
        val manifest: UpdateManifest,
        val abi: String,
        val artifact: ApkArtifact,
        val delta: DeltaArtifact? = null,
        val source: UpdateSource = UpdateSource.GITHUB,
    ) : UpdateUiState()
    data class Downloading(
        val manifest: UpdateManifest,
        val abi: String,
        val artifact: ApkArtifact,
        val isDelta: Boolean,
        val progress: Float,
        val bytesRead: Long,
        val totalBytes: Long,
        val source: UpdateSource = UpdateSource.GITHUB,
    ) : UpdateUiState()
    data class Verifying(
        val manifest: UpdateManifest,
        val abi: String,
        val artifact: ApkArtifact,
        val isDelta: Boolean,
        val source: UpdateSource = UpdateSource.GITHUB,
    ) : UpdateUiState()
    data class ReadyToInstall(
        val manifest: UpdateManifest,
        val abi: String,
        val artifact: ApkArtifact,
        val apkFile: File,
        val needsUnknownSources: Boolean = false,
        val source: UpdateSource = UpdateSource.GITHUB,
    ) : UpdateUiState()
    data class Failed(
        val message: String,
        val manifest: UpdateManifest? = null,
        val abi: String? = null,
        val artifact: ApkArtifact? = null,
        val delta: DeltaArtifact? = null,
        val source: UpdateSource = UpdateSource.GITHUB,
    ) : UpdateUiState()
}

object AppUpdater {

    const val GITHUB_REPO = "ArminDevA/ArminNG"
    const val RELEASES_URL = "https://github.com/$GITHUB_REPO/releases"
    // List endpoint, NOT /releases/latest: the repo also ships Windows
    // releases (windows-vX.Y.Z) that can hold the Latest slot, which
    // would hide the Android release from the updater. The newest
    // Android vX.Y.Z tag is selected from this list instead.
    const val RELEASES_API_URL = "https://api.github.com/repos/$GITHUB_REPO/releases?per_page=20"
    const val MANIFEST_ASSET_NAME = "version-release.json"

    /** Pinned official release APK certificate SHA-256 fingerprint (hard-checked before install in release builds). */
    const val PINNED_RELEASE_SIGNER_SHA256 = "7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317"

    /** Pinned Ed25519 public key (raw 32-byte hex) for verifying signed update manifests. */
    const val MANIFEST_ED25519_PUBKEY_HEX = "cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1"

    private val GITHUB_HOSTS = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )
    // Google Drive mirror hosts. drive.google.com/docs.google.com serve the
    // uc?export=download entry point; drive.usercontent.google.com is where
    // Drive redirects the actual file bytes. Redirects are still followed
    // manually and every hop must stay on this allowlist.
    private val DRIVE_HOSTS = setOf(
        "drive.google.com",
        "docs.google.com",
        "drive.usercontent.google.com",
    )
    private val ALLOWED_HOSTS = GITHUB_HOSTS + DRIVE_HOSTS

    // Stable Drive file IDs: each release replaces these files in place, so
    // the IDs (and therefore the download URLs) never change. They are the
    // bootstrap fallback when GitHub is slow/unreachable before any signed
    // manifest could be fetched; the manifest/APK fetched through them is
    // verified exactly like the GitHub copy (Ed25519 + SHA-256 + signer pin).
    const val DRIVE_MANIFEST_FILE_ID = "1joVLi0C-MUgOwnTnwIgEp05veSDD1D_Q"
    val DRIVE_APK_FILE_IDS = mapOf(
        "arm64-v8a" to "1RNGcxCAurIqF21AU9e1WURzBcwoVpTeP",
        "armeabi-v7a" to "1gLXxl_37vLc9lC652XA2oJOwbBBK-azB",
    )
    val DRIVE_DELTA_FILE_IDS = mapOf(
        "arm64-v8a" to "1VznH7ZZgWeVKEO9dkkCYI-huCf79GWg6",
        "armeabi-v7a" to "1x9_figSBsSuTevRxHvqT1Mi23fmPhd_d",
    )

    /** GitHub gets this head start before the Drive manifest check starts. */
    const val MANIFEST_GITHUB_HEAD_START_MS = 4_000L
    /** A monitored download slower than this over the window is abandoned. */
    const val DOWNLOAD_MIN_BYTES_PER_SEC = 50L * 1024L
    const val DOWNLOAD_SLOW_WINDOW_MS = 8_000L
    const val DOWNLOAD_STALL_MS = 10_000L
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

    fun isGitHubUpdateUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        return uri.scheme?.lowercase() == "https" && uri.host?.lowercase() in GITHUB_HOSTS
    }

    fun isDriveUpdateUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        return uri.scheme?.lowercase() == "https" && uri.host?.lowercase() in DRIVE_HOSTS
    }

    fun sourceForUrl(url: String): UpdateSource =
        if (isDriveUpdateUrl(url)) UpdateSource.DRIVE else UpdateSource.GITHUB

    fun driveDownloadUrl(fileId: String): String =
        "https://drive.google.com/uc?export=download&id=$fileId"

    val DRIVE_MANIFEST_URL: String get() = driveDownloadUrl(DRIVE_MANIFEST_FILE_ID)

    /**
     * Drive mirror URL for an APK: the signed manifest's driveUrl wins; the
     * embedded stable file ID is the bootstrap fallback for manifests that
     * predate driveUrl. Null when neither exists (unknown ABI).
     */
    fun driveFallbackUrlForApk(abi: String, artifact: ApkArtifact): String? =
        artifact.driveUrl?.takeIf { isDriveUpdateUrl(it) }
            ?: DRIVE_APK_FILE_IDS[abi]?.let { driveDownloadUrl(it) }

    /** Same as [driveFallbackUrlForApk], for a delta artifact. */
    fun driveFallbackUrlForDelta(abi: String, delta: DeltaArtifact): String? =
        delta.driveUrl?.takeIf { isDriveUpdateUrl(it) }
            ?: DRIVE_DELTA_FILE_IDS[abi]?.let { driveDownloadUrl(it) }

    /**
     * Pure race policy: start the Drive manifest check when GitHub failed
     * outright, or when it still has not finished after the head start.
     */
    fun shouldStartDriveFallback(
        githubElapsedMs: Long,
        githubFinished: Boolean,
        githubFailed: Boolean,
    ): Boolean = githubFailed || (!githubFinished && githubElapsedMs >= MANIFEST_GITHUB_HEAD_START_MS)

    /**
     * Pure race policy: a Drive manifest that is newer than the installed
     * version is accepted immediately (it is Ed25519-verified). A Drive
     * manifest that is NOT newer might just be a stale mirror while GitHub
     * already published something newer, so it is only accepted once the
     * GitHub check has finished (failed) too.
     */
    fun shouldAcceptDriveManifest(
        driveVersionCode: Int,
        currentVersionCode: Int,
        githubFinished: Boolean,
    ): Boolean = githubFinished || driveVersionCode > currentVersionCode

    /**
     * Download order: the source that served the manifest goes first (if
     * GitHub was too slow for the manifest it is probably too slow for the
     * APK too), the other mirror is the fallback. Duplicates/nulls dropped.
     */
    fun orderedDownloadUrls(
        githubUrl: String?,
        driveUrl: String?,
        preferredSource: UpdateSource,
    ): List<Pair<UpdateSource, String>> {
        val github = githubUrl?.takeIf { isAllowedUpdateUrl(it) }
            ?.let { UpdateSource.GITHUB to it }
        val drive = driveUrl?.takeIf { isDriveUpdateUrl(it) }
            ?.let { UpdateSource.DRIVE to it }
        val ordered = if (preferredSource == UpdateSource.DRIVE) {
            listOfNotNull(drive, github)
        } else {
            listOfNotNull(github, drive)
        }
        return ordered.distinctBy { it.second }
    }

    /**
     * After GitHub was abandoned for slowness and the Drive mirror then
     * failed (e.g. stale mirror -> SHA-256 mismatch during the publish
     * window), one final unmonitored GitHub attempt is worthwhile. Never
     * loop: at most one such retry, and only in that exact situation.
     */
    fun shouldRetryGitHubAfterDriveFailure(
        firstSource: UpdateSource,
        firstAbortedForSlowness: Boolean,
        driveFailed: Boolean,
        alreadyRetried: Boolean,
    ): Boolean = firstSource == UpdateSource.GITHUB && firstAbortedForSlowness &&
        driveFailed && !alreadyRetried

    /**
     * Pure throughput/stall monitor for one download attempt. Feed it byte
     * counts; [shouldAbort] is true when no byte arrived for
     * [DOWNLOAD_STALL_MS], or the average rate over the last
     * [DOWNLOAD_SLOW_WINDOW_MS] stayed below [DOWNLOAD_MIN_BYTES_PER_SEC].
     * Never aborts in the last 5% of a known-size download (restarting
     * would waste more than finishing slowly).
     */
    class DownloadSpeedMonitor(
        private val startMs: Long,
        private val minBytesPerSec: Long = DOWNLOAD_MIN_BYTES_PER_SEC,
        private val slowWindowMs: Long = DOWNLOAD_SLOW_WINDOW_MS,
        private val stallMs: Long = DOWNLOAD_STALL_MS,
    ) {
        private val samples = ArrayDeque<Pair<Long, Long>>().apply { add(startMs to 0L) }
        private var lastByteMs: Long = startMs
        private var lastBytes: Long = 0L

        @Synchronized
        fun shouldAbort(nowMs: Long, bytesRead: Long, totalBytes: Long = 0L): Boolean {
            if (bytesRead > lastBytes) {
                lastBytes = bytesRead
                lastByteMs = nowMs
            }
            samples.addLast(nowMs to bytesRead)
            // Keep the newest sample at or before the window start, drop older.
            while (samples.size > 2 && samples[1].first <= nowMs - slowWindowMs) {
                samples.removeFirst()
            }
            if (totalBytes > 0 && bytesRead >= totalBytes * 95 / 100) return false
            if (nowMs - lastByteMs >= stallMs) return true
            if (nowMs - startMs < slowWindowMs) return false
            val (windowStartMs, windowStartBytes) = samples.first()
            val windowMs = nowMs - windowStartMs
            if (windowMs < slowWindowMs) return false
            val rateBytesPerSec = (bytesRead - windowStartBytes) * 1000L / windowMs
            return rateBytesPerSec < minBytesPerSec
        }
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
            if (artifact.driveUrl != null && !isDriveUpdateUrl(artifact.driveUrl)) {
                return "Update manifest APK driveUrl for $abi is not a Drive URL"
            }
            if (!(allowEmptyApkSha && artifact.sha256.isEmpty()) &&
                !SignerInfo.isValidSha256Hex(artifact.sha256)
            ) {
                return "Update manifest APK SHA-256 for $abi is malformed"
            }
            if (artifact.sizeBytes < 0L) return "Update manifest APK size for $abi is invalid"
            for (delta in artifact.deltas) {
                if (!isAllowedUpdateUrl(delta.url) ||
                    (delta.driveUrl != null && !isDriveUpdateUrl(delta.driveUrl)) ||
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
                // Optional signed Drive mirror; a non-Drive value is dropped
                // (never trusted as a fallback), the GitHub URL still works.
                val driveUrl = item.optString("driveUrl", "").trim()
                    .takeIf { isDriveUpdateUrl(it) }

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
                        val deltaDriveUrl = dObj.optString("driveUrl", "").trim()
                            .takeIf { isDriveUpdateUrl(it) }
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
                                    driveUrl = deltaDriveUrl,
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
                    driveUrl = driveUrl,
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
     * Parses one GitHub release object. Finds the signed manifest asset;
     * also builds a fallback manifest (versionCode = -1, full APK only, signer pin
     * still hard-checked before install) from APK assets when no manifest is attached.
     */
    fun parseGitHubRelease(jsonText: String): GitHubRelease? =
        runCatching { parseGitHubReleaseObject(JSONObject(jsonText)) }.getOrNull()

    /**
     * Parses the releases LIST and returns the newest Android release:
     * only plain vX.Y.Z tags count (windows-vX.Y.Z and any other prefixed
     * tags are ignored), drafts and prereleases are skipped, and the
     * highest version wins regardless of list order or which release
     * GitHub currently marks as Latest.
     */
    fun parseLatestAndroidRelease(jsonText: String): GitHubRelease? {
        return runCatching {
            val arr = JSONArray(jsonText)
            var best: JSONObject? = null
            var bestVersion = ""
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) continue
                val tag = obj.optString("tag_name", "").trim()
                if (!ANDROID_RELEASE_TAG.matches(tag)) continue
                val version = tag.removePrefix("v")
                if (best == null || compareVersionNames(version, bestVersion) > 0) {
                    best = obj
                    bestVersion = version
                }
            }
            best?.let { parseGitHubReleaseObject(it) }
        }.getOrNull()
    }

    private val ANDROID_RELEASE_TAG = Regex("^v\\d+\\.\\d+\\.\\d+$")

    private fun parseGitHubReleaseObject(obj: JSONObject): GitHubRelease? {
        return runCatching {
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

    private sealed class ManifestFetchResult {
        abstract val source: UpdateSource
        data class Success(
            val manifest: UpdateManifest,
            override val source: UpdateSource,
            val tagName: String? = null,
            val usedUnsignedFallback: Boolean = false,
        ) : ManifestFetchResult()
        data class Failure(
            val message: String,
            override val source: UpdateSource,
        ) : ManifestFetchResult()
    }

    /** Returns body text, or null + a concrete error (HTTP status surfaced,
     * never a generic "timeout" for an HTTP failure). */
    private suspend fun fetchUpdateText(
        url: String,
        maxBytes: Int,
        currentVersionName: String,
    ): Pair<String?, String?> {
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

    /** GitHub pipeline: releases list -> newest Android vX.Y.Z release
     * -> signed manifest asset -> verify.
     * Fail-closed exactly as before: a manifest asset that fails to fetch or
     * verify, or no manifest asset at all in release, is a Failure (the
     * caller may then try the Drive mirror of the same signed manifest). */
    private suspend fun fetchGitHubManifest(
        currentVersionName: String,
        isDebug: Boolean,
    ): ManifestFetchResult {
        val (releaseJson, releaseError) =
            fetchUpdateText(RELEASES_API_URL, MAX_RELEASE_JSON_BYTES, currentVersionName)
        if (releaseJson == null) {
            return ManifestFetchResult.Failure(
                "Could not fetch releases list: ${releaseError ?: "network unreachable"}",
                UpdateSource.GITHUB,
            )
        }
        val release = parseLatestAndroidRelease(releaseJson)
            ?: return ManifestFetchResult.Failure("Invalid GitHub release data", UpdateSource.GITHUB)
        if (release.manifestAssetUrl != null) {
            // A manifest asset exists: fetch/verify failure is a hard error
            // for this source. Never fall back to the unsigned APK list.
            val (bodyText, fetchError) =
                fetchUpdateText(release.manifestAssetUrl, MAX_MANIFEST_BYTES, currentVersionName)
            if (bodyText == null) {
                return ManifestFetchResult.Failure(
                    "Could not fetch signed update manifest: ${fetchError ?: "network unreachable"}",
                    UpdateSource.GITHUB,
                )
            }
            val manifest = if (!isDebug) {
                parseAndVerifySignedManifest(bodyText)
            } else {
                // Debug builds may use an unsigned manifest asset for local
                // testing, but still never the asset fallback.
                parseAndVerifySignedManifest(bodyText) ?: parseManifest(bodyText)
            } ?: return ManifestFetchResult.Failure(
                "Manifest signature verification failed (Ed25519)",
                UpdateSource.GITHUB,
            )
            return ManifestFetchResult.Success(manifest, UpdateSource.GITHUB, tagName = release.tagName)
        }
        if (!isDebug) {
            // No signed manifest at all: fail closed in release.
            return ManifestFetchResult.Failure(
                "Latest Android release has no signed update manifest; refusing unsigned update",
                UpdateSource.GITHUB,
            )
        }
        val fallback = release.fallbackManifest
            ?: return ManifestFetchResult.Failure(
                "No compatible APK found in latest Android GitHub release",
                UpdateSource.GITHUB,
            )
        return ManifestFetchResult.Success(
            fallback, UpdateSource.GITHUB,
            tagName = release.tagName, usedUnsignedFallback = true,
        )
    }

    /** Drive mirror pipeline: the same signed manifest file, replaced in
     * place at a stable file ID. Ed25519 verification is identical; there
     * is no release tag to bind to on this transport. */
    private suspend fun fetchDriveManifest(
        currentVersionName: String,
        isDebug: Boolean,
    ): ManifestFetchResult {
        val (bodyText, fetchError) =
            fetchUpdateText(DRIVE_MANIFEST_URL, MAX_MANIFEST_BYTES, currentVersionName)
        if (bodyText == null) {
            return ManifestFetchResult.Failure(
                "Could not fetch signed update manifest from Google Drive: " +
                    (fetchError ?: "network unreachable"),
                UpdateSource.DRIVE,
            )
        }
        val manifest = if (!isDebug) {
            parseAndVerifySignedManifest(bodyText)
        } else {
            parseAndVerifySignedManifest(bodyText) ?: parseManifest(bodyText)
        } ?: return ManifestFetchResult.Failure(
            "Drive manifest signature verification failed (Ed25519)",
            UpdateSource.DRIVE,
        )
        return ManifestFetchResult.Success(manifest, UpdateSource.DRIVE)
    }

    fun checkForUpdate(
        context: Context,
        currentVersionCode: Int,
        currentVersionName: String,
    ) {
        if (_state.value is UpdateUiState.Downloading || _state.value is UpdateUiState.Verifying) return
        val appCtx = context.applicationContext
        activeJob?.cancel()
        _state.value = UpdateUiState.Checking(UpdateSource.GITHUB)
        activeJob = scope.launch {
            try {
                val isDebug = app.subscanner.android.BuildConfig.DEBUG
                // Race: GitHub is primary and gets a head start. The Drive
                // mirror check starts only if GitHub failed outright or is
                // still unfinished after MANIFEST_GITHUB_HEAD_START_MS, so a
                // fast GitHub behaves exactly as before (no Drive traffic).
                val accepted: ManifestFetchResult.Success? = coroutineScope {
                    val github = async { fetchGitHubManifest(currentVersionName, isDebug) }
                    val headStart = withTimeoutOrNull(MANIFEST_GITHUB_HEAD_START_MS) { github.await() }
                    if (headStart is ManifestFetchResult.Success) {
                        return@coroutineScope headStart
                    }
                    // GitHub failed fast or is slow: bring in the mirror.
                    _state.value = UpdateUiState.Checking(UpdateSource.DRIVE)
                    val drive = async { fetchDriveManifest(currentVersionName, isDebug) }
                    var githubResult: ManifestFetchResult? = headStart
                    var driveResult: ManifestFetchResult? = null
                    var winner: ManifestFetchResult.Success? = null
                    while (winner == null && (githubResult == null || driveResult == null)) {
                        val result = when {
                            githubResult == null && driveResult == null -> select {
                                github.onAwait { it }
                                drive.onAwait { it }
                            }
                            githubResult == null -> github.await()
                            else -> drive.await()
                        }
                        if (result.source == UpdateSource.GITHUB) {
                            githubResult = result
                        } else {
                            driveResult = result
                        }
                        if (result is ManifestFetchResult.Success) {
                            val accept = result.source == UpdateSource.GITHUB ||
                                shouldAcceptDriveManifest(
                                    result.manifest.versionCode,
                                    currentVersionCode,
                                    githubFinished = githubResult != null,
                                )
                            if (accept) winner = result
                            // A not-newer Drive manifest while GitHub is still
                            // pending may be a stale mirror: keep waiting.
                        }
                    }
                    // Cancel whichever source lost / is still running.
                    github.cancel()
                    drive.cancel()
                    winner
                        ?: (driveResult as? ManifestFetchResult.Success)
                        ?: (githubResult as? ManifestFetchResult.Success)
                        ?: run {
                            val gh = (githubResult as? ManifestFetchResult.Failure)?.message
                            val dr = (driveResult as? ManifestFetchResult.Failure)?.message
                            _state.value = UpdateUiState.Failed(
                                listOfNotNull(gh, dr).joinToString(" · ")
                                    .ifEmpty { "Update check failed" },
                            )
                            null
                        }
                }
                if (accepted == null) return@launch // Failed state already set
                val manifest = accepted.manifest
                // Tag binding only applies to the GitHub transport, where a
                // release tag exists; the Drive copy is bound by its Ed25519
                // signature + pinned signer instead.
                if (accepted.tagName != null && !isTagBoundToManifest(accepted.tagName, manifest)) {
                    _state.value = UpdateUiState.Failed(
                        "Release tag ${accepted.tagName} does not match signed manifest version ${manifest.versionName}",
                    )
                    return@launch
                }
                val validationError = validateManifest(
                    manifest,
                    requirePinnedSigner = !isDebug,
                    allowEmptyApkSha = accepted.usedUnsignedFallback,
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
                    _state.value = UpdateUiState.UpToDate(currentVersionName, accepted.source)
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
                    source = accepted.source,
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
        val preferredSource: UpdateSource
        when (current) {
            is UpdateUiState.Available -> {
                manifest = current.manifest
                abi = current.abi
                artifact = current.artifact
                delta = current.delta
                preferredSource = current.source
            }
            is UpdateUiState.Failed -> {
                manifest = current.manifest ?: return
                abi = current.abi ?: return
                artifact = current.artifact ?: return
                delta = current.delta
                preferredSource = current.source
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
                var deliveredSource = preferredSource
                if (delta != null) {
                    val patchSource = downloadFileWithProgress(
                        githubUrl = delta.url,
                        driveUrl = driveFallbackUrlForDelta(abi, delta),
                        preferredSource = preferredSource,
                        dest = partFile,
                        expectedSize = delta.sizeBytes,
                        expectedSha256 = delta.sha256,
                        manifest = manifest,
                        abi = abi,
                        artifact = artifact,
                        delta = delta,
                        isDelta = true,
                    )
                    if (patchSource != null) {
                        deliveredSource = patchSource
                        _state.value = UpdateUiState.Verifying(
                            manifest, abi, artifact, isDelta = true, source = patchSource,
                        )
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
                    val fullSource = downloadFileWithProgress(
                        githubUrl = artifact.url,
                        driveUrl = driveFallbackUrlForApk(abi, artifact),
                        preferredSource = preferredSource,
                        dest = partFile,
                        expectedSize = artifact.sizeBytes,
                        expectedSha256 = artifact.sha256,
                        manifest = manifest,
                        abi = abi,
                        artifact = artifact,
                        delta = delta,
                        isDelta = false,
                    )
                    if (fullSource == null) {
                        partFile.delete()
                        return@launch
                    }
                    deliveredSource = fullSource
                    _state.value = UpdateUiState.Verifying(
                        manifest, abi, artifact, isDelta = false, source = fullSource,
                    )

                    val magicOk = partFile.inputStream().use { inp ->
                        val hdr = ByteArray(4)
                        inp.read(hdr) == 4 && hdr[0] == 0x50.toByte() && hdr[1] == 0x4B.toByte() &&
                            hdr[2] == 0x03.toByte() && hdr[3] == 0x04.toByte()
                    }
                    if (!magicOk) {
                        partFile.delete()
                        _state.value = UpdateUiState.Failed(
                            "Downloaded file is not a valid APK",
                            manifest, abi, artifact, delta, deliveredSource,
                        )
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
                    InstallLaunchResult.Launched -> UpdateUiState.ReadyToInstall(
                        manifest, abi, artifact, finalFile,
                        needsUnknownSources = false, source = deliveredSource,
                    )
                    InstallLaunchResult.NeedsUnknownSources -> UpdateUiState.ReadyToInstall(
                        manifest, abi, artifact, finalFile,
                        needsUnknownSources = true, source = deliveredSource,
                    )
                    is InstallLaunchResult.Error -> UpdateUiState.Failed(
                        launch.message, manifest, abi, artifact, delta, deliveredSource,
                    )
                }
            } catch (_: CancellationException) {
                partFile.delete()
                finalFile.delete()
            } catch (e: Exception) {
                partFile.delete()
                finalFile.delete()
                _state.value = UpdateUiState.Failed(
                    e.message ?: e.javaClass.simpleName,
                    manifest, abi, artifact, delta, preferredSource,
                )
            }
        }
    }

    private sealed class DownloadAttemptOutcome {
        data object Success : DownloadAttemptOutcome()
        data class Failed(
            val message: String,
            val abortedForSlowness: Boolean = false,
            /** Fatal failures (size cap) are identical on every mirror. */
            val fatal: Boolean = false,
        ) : DownloadAttemptOutcome()
    }

    /**
     * Downloads [githubUrl] (primary) with the Drive mirror [driveUrl] as
     * automatic fallback, or Drive first when the manifest itself came from
     * Drive ([preferredSource]). The first attempt is speed-monitored when a
     * fallback exists: sustained <50 KB/s over 8s or a 10s stall aborts it
     * and restarts from the other mirror (no resume; SHA-256 is verified on
     * whichever copy completes, so a stale mirror can never install). If
     * GitHub was abandoned for slowness and Drive then fails, one final
     * unmonitored GitHub attempt runs. Returns the source that delivered a
     * verified file, or null (Failed state set unless [isDelta], whose
     * failure silently falls back to the full APK).
     */
    private suspend fun downloadFileWithProgress(
        githubUrl: String?,
        driveUrl: String?,
        preferredSource: UpdateSource,
        dest: File,
        expectedSize: Long,
        expectedSha256: String,
        manifest: UpdateManifest,
        abi: String,
        artifact: ApkArtifact,
        delta: DeltaArtifact?,
        isDelta: Boolean,
    ): UpdateSource? {
        val attempts = orderedDownloadUrls(githubUrl, driveUrl, preferredSource)
        if (attempts.isEmpty()) {
            if (!isDelta) {
                _state.value = UpdateUiState.Failed(
                    "Invalid download URL", manifest, abi, artifact, delta, preferredSource,
                )
            }
            return null
        }
        var lastFailure: DownloadAttemptOutcome.Failed? = null
        var firstAbortedForSlowness = false
        for ((index, attempt) in attempts.withIndex()) {
            val (source, url) = attempt
            val monitored = index == 0 && attempts.size > 1
            when (val outcome = downloadAttempt(
                url = url,
                source = source,
                monitored = monitored,
                dest = dest,
                expectedSize = expectedSize,
                expectedSha256 = expectedSha256,
                manifest = manifest,
                abi = abi,
                artifact = artifact,
                isDelta = isDelta,
            )) {
                DownloadAttemptOutcome.Success -> return source
                is DownloadAttemptOutcome.Failed -> {
                    if (index == 0) firstAbortedForSlowness = outcome.abortedForSlowness
                    lastFailure = outcome
                    dest.delete()
                    if (outcome.fatal) break
                }
            }
        }
        // GitHub abandoned for slowness + Drive mirror failed (stale mirror
        // during the publish window?): one last unmonitored GitHub attempt.
        if (attempts.size > 1 && lastFailure?.fatal != true &&
            shouldRetryGitHubAfterDriveFailure(
                firstSource = attempts[0].first,
                firstAbortedForSlowness = firstAbortedForSlowness,
                driveFailed = true,
                alreadyRetried = false,
            )
        ) {
            val (source, url) = attempts[0]
            when (val outcome = downloadAttempt(
                url = url,
                source = source,
                monitored = false,
                dest = dest,
                expectedSize = expectedSize,
                expectedSha256 = expectedSha256,
                manifest = manifest,
                abi = abi,
                artifact = artifact,
                isDelta = isDelta,
            )) {
                DownloadAttemptOutcome.Success -> return source
                is DownloadAttemptOutcome.Failed -> {
                    lastFailure = outcome
                    dest.delete()
                }
            }
        }
        if (!isDelta) {
            _state.value = UpdateUiState.Failed(
                lastFailure?.message ?: "Download failed",
                manifest, abi, artifact, delta, attempts.last().first,
            )
        }
        return null
    }

    /** One download attempt from one mirror. When [monitored], a watchdog
     * cancels the OkHttp call if throughput/stall limits are breached —
     * including before headers arrive, since the monitor starts at attempt
     * start and the watchdog holds the in-flight call. */
    private suspend fun downloadAttempt(
        url: String,
        source: UpdateSource,
        monitored: Boolean,
        dest: File,
        expectedSize: Long,
        expectedSha256: String,
        manifest: UpdateManifest,
        abi: String,
        artifact: ApkArtifact,
        isDelta: Boolean,
    ): DownloadAttemptOutcome {
        _state.value = UpdateUiState.Downloading(
            manifest, abi, artifact, isDelta, 0f, 0L, expectedSize, source,
        )
        val activeCall = AtomicReference<Call?>(null)
        val slowAbort = AtomicBoolean(false)
        val bytesCounter = AtomicLong(0L)
        val totalCounter = AtomicLong(expectedSize)
        return try {
            coroutineScope {
                val watchdog = if (monitored) {
                    val monitor = DownloadSpeedMonitor(System.currentTimeMillis())
                    launch {
                        while (true) {
                            delay(500)
                            if (monitor.shouldAbort(
                                    System.currentTimeMillis(),
                                    bytesCounter.get(),
                                    totalCounter.get(),
                                )
                            ) {
                                slowAbort.set(true)
                                activeCall.get()?.cancel()
                                break
                            }
                        }
                    }
                } else {
                    null
                }
                try {
                    val (resp, fetchError) = executeFollowingRedirects(
                        downloadClient,
                        Request.Builder().url(url).header("User-Agent", "SubScannerAndroid").build(),
                        onCallStarted = { activeCall.set(it) },
                    )
                    if (resp == null) {
                        return@coroutineScope if (slowAbort.get()) {
                            DownloadAttemptOutcome.Failed(
                                "Download too slow, switching source",
                                abortedForSlowness = true,
                            )
                        } else {
                            DownloadAttemptOutcome.Failed(
                                "Download failed: ${fetchError ?: "network unreachable"}",
                            )
                        }
                    }
                    val digest = MessageDigest.getInstance("SHA-256")
                    var bytesRead = 0L
                    val httpFailure: DownloadAttemptOutcome.Failed? = resp.use { r ->
                        if (!r.isSuccessful) {
                            return@use DownloadAttemptOutcome.Failed(
                                "Download failed: HTTP ${r.code} from ${r.request.url.host}",
                            )
                        }
                        val body = r.body
                            ?: return@use DownloadAttemptOutcome.Failed("Empty response")
                        val total = body.contentLength().takeIf { it > 0 } ?: expectedSize
                        totalCounter.set(total)
                        var lastEmitMs = 0L
                        body.byteStream().use { input ->
                            dest.outputStream().use { out ->
                                val buf = ByteArray(32 * 1024)
                                while (true) {
                                    val read = input.read(buf)
                                    if (read <= 0) break
                                    bytesRead += read
                                    bytesCounter.set(bytesRead)
                                    if (bytesRead > MAX_APK_BYTES) {
                                        throw IOException("Update exceeds safety size cap")
                                    }
                                    out.write(buf, 0, read)
                                    digest.update(buf, 0, read)
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmitMs > 100 || (total > 0 && bytesRead >= total)) {
                                        lastEmitMs = now
                                        val prog = if (total > 0) {
                                            (bytesRead.toFloat() / total).coerceIn(0f, 1f)
                                        } else {
                                            0f
                                        }
                                        _state.value = UpdateUiState.Downloading(
                                            manifest, abi, artifact, isDelta,
                                            prog, bytesRead, total, source,
                                        )
                                    }
                                }
                            }
                        }
                        null
                    }
                    if (httpFailure != null) return@coroutineScope httpFailure
                    if (slowAbort.get()) {
                        return@coroutineScope DownloadAttemptOutcome.Failed(
                            "Download too slow, switching source",
                            abortedForSlowness = true,
                        )
                    }
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (expectedSha256.isNotEmpty() &&
                        !actualSha.equals(expectedSha256, ignoreCase = true)
                    ) {
                        return@coroutineScope DownloadAttemptOutcome.Failed(
                            "SHA-256 verification failed",
                        )
                    }
                    DownloadAttemptOutcome.Success
                } finally {
                    watchdog?.cancel()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (slowAbort.get()) {
                DownloadAttemptOutcome.Failed(
                    "Download too slow, switching source",
                    abortedForSlowness = true,
                )
            } else {
                DownloadAttemptOutcome.Failed(
                    "Download failed: ${e.message ?: e.javaClass.simpleName}",
                    fatal = e.message?.contains("safety size cap") == true,
                )
            }
        }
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
        onCallStarted: ((Call) -> Unit)? = null,
    ): Pair<Response?, String?> {
        var request = initialRequest
        var hops = 0
        while (true) {
            val (resp, error) = executeCancellable(client, request, onCallStarted)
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
        onCallStarted: ((Call) -> Unit)? = null,
    ): Pair<Response?, String?> =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            onCallStarted?.invoke(call)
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
