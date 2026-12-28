package app.subscanner.android

import app.subscanner.android.core.ApkArtifact
import app.subscanner.android.core.AppUpdater
import app.subscanner.android.core.DeltaArtifact
import app.subscanner.android.core.UpdateManifest
import app.subscanner.android.core.UpdateSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.3.2: Google Drive mirror fallback for the updater (transport only;
 * Ed25519/SHA-256/signer verification unchanged). */
class DriveFallbackTests {

    private val pin = AppUpdater.PINNED_RELEASE_SIGNER_SHA256
    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)
    private val ghApk =
        "https://github.com/Armin13891219A/ArminNG/releases/download/v1.3.2/ArminNg-1.3.2-arm64-v8a-release.apk"
    private val driveApk =
        "https://drive.google.com/uc?export=download&id=1RNGcxCAurIqF21AU9e1WURzBcwoVpTeP"

    @Test
    fun driveHostsAllowlistedButOnlyHttps() {
        assertTrue(AppUpdater.isAllowedUpdateUrl(driveApk))
        assertTrue(AppUpdater.isAllowedUpdateUrl("https://docs.google.com/uc?export=download&id=x"))
        assertTrue(
            AppUpdater.isAllowedUpdateUrl(
                "https://drive.usercontent.google.com/download?id=x&export=download",
            ),
        )
        assertFalse(AppUpdater.isAllowedUpdateUrl("http://drive.google.com/uc?id=x"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://drive.google.com.evil.example/uc?id=x"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://usercontent.google.com/download?id=x"))
        assertTrue(AppUpdater.isDriveUpdateUrl(driveApk))
        assertFalse(AppUpdater.isDriveUpdateUrl(ghApk))
        assertTrue(AppUpdater.isGitHubUpdateUrl(ghApk))
        assertFalse(AppUpdater.isGitHubUpdateUrl(driveApk))
        assertEquals(UpdateSource.DRIVE, AppUpdater.sourceForUrl(driveApk))
        assertEquals(UpdateSource.GITHUB, AppUpdater.sourceForUrl(ghApk))
    }

    @Test
    fun embeddedStableDriveIds() {
        assertEquals(
            "https://drive.google.com/uc?export=download&id=1joVLi0C-MUgOwnTnwIgEp05veSDD1D_Q",
            AppUpdater.DRIVE_MANIFEST_URL,
        )
        assertEquals("1RNGcxCAurIqF21AU9e1WURzBcwoVpTeP", AppUpdater.DRIVE_APK_FILE_IDS["arm64-v8a"])
        assertEquals("1gLXxl_37vLc9lC652XA2oJOwbBBK-azB", AppUpdater.DRIVE_APK_FILE_IDS["armeabi-v7a"])
        assertEquals("1VznH7ZZgWeVKEO9dkkCYI-huCf79GWg6", AppUpdater.DRIVE_DELTA_FILE_IDS["arm64-v8a"])
        assertEquals("1x9_figSBsSuTevRxHvqT1Mi23fmPhd_d", AppUpdater.DRIVE_DELTA_FILE_IDS["armeabi-v7a"])
    }

    @Test
    fun manifestDriveUrlParsingAndValidation() {
        val json = """
            {
              "versionCode": 47, "versionName": "1.3.2", "signerSha256": "$pin",
              "releaseUrl": "https://github.com/Armin13891219A/ArminNG/releases/tag/v1.3.2",
              "apks": {
                "arm64-v8a": {
                  "url": "$ghApk", "driveUrl": "$driveApk",
                  "sha256": "$shaA", "sizeBytes": 26000000,
                  "deltas": [{
                    "fromVersionCode": 46, "baseSha256": "$shaB",
                    "baseSignerSha256": "$pin",
                    "url": "https://github.com/Armin13891219A/ArminNG/releases/download/v1.3.2/d.ssdelta",
                    "driveUrl": "https://drive.google.com/uc?export=download&id=1VznH7ZZgWeVKEO9dkkCYI-huCf79GWg6",
                    "sha256": "$shaA", "sizeBytes": 2000000
                  }]
                },
                "armeabi-v7a": {
                  "url": "https://github.com/Armin13891219A/ArminNG/releases/download/v1.3.2/a.apk",
                  "driveUrl": "https://evil.example.com/a.apk",
                  "sha256": "$shaA", "sizeBytes": 26000000,
                  "deltas": [{
                    "fromVersionCode": 46, "baseSha256": "$shaB",
                    "baseSignerSha256": "$pin",
                    "url": "https://github.com/Armin13891219A/ArminNG/releases/download/v1.3.2/d2.ssdelta",
                    "driveUrl": "http://drive.google.com/uc?id=x",
                    "sha256": "$shaA", "sizeBytes": 2000000
                  }]
                }
              }
            }
        """.trimIndent()
        val manifest = AppUpdater.parseManifest(json)
        assertNotNull(manifest)
        val arm64 = manifest!!.apks["arm64-v8a"]!!
        assertEquals(driveApk, arm64.driveUrl)
        assertEquals(
            "https://drive.google.com/uc?export=download&id=1VznH7ZZgWeVKEO9dkkCYI-huCf79GWg6",
            arm64.deltas.single().driveUrl,
        )
        // Non-Drive / non-https driveUrl values are dropped, never trusted.
        val armeabi = manifest.apks["armeabi-v7a"]!!
        assertNull(armeabi.driveUrl)
        assertNull(armeabi.deltas.single().driveUrl)
        assertNull(AppUpdater.validateManifest(manifest, requirePinnedSigner = true))

        // A hand-built manifest with a bogus driveUrl fails validation.
        val bogus = UpdateManifest(
            versionCode = 47, versionName = "1.3.2", releaseNotes = "",
            releaseUrl = AppUpdater.RELEASES_URL,
            apks = mapOf(
                "arm64-v8a" to ApkArtifact(
                    url = ghApk, sha256 = shaA, sizeBytes = 1,
                    driveUrl = "https://evil.example.com/a.apk",
                ),
            ),
            signerSha256 = pin,
        )
        assertNotNull(AppUpdater.validateManifest(bogus, requirePinnedSigner = true))
    }

    @Test
    fun driveFallbackUrlPrefersSignedDriveUrlThenEmbeddedId() {
        val withDrive = ApkArtifact(url = ghApk, sha256 = shaA, sizeBytes = 1, driveUrl = driveApk)
        assertEquals(driveApk, AppUpdater.driveFallbackUrlForApk("arm64-v8a", withDrive))
        val without = ApkArtifact(url = ghApk, sha256 = shaA, sizeBytes = 1)
        assertEquals(driveApk, AppUpdater.driveFallbackUrlForApk("arm64-v8a", without))
        assertEquals(
            "https://drive.google.com/uc?export=download&id=1gLXxl_37vLc9lC652XA2oJOwbBBK-azB",
            AppUpdater.driveFallbackUrlForApk("armeabi-v7a", without),
        )
        assertNull(AppUpdater.driveFallbackUrlForApk("x86_64", without))

        val delta = DeltaArtifact(
            fromVersionCode = 46, baseSha256 = shaB, baseSignerSha256 = pin,
            url = "https://github.com/x/d.ssdelta", sha256 = shaA, sizeBytes = 1,
        )
        assertEquals(
            "https://drive.google.com/uc?export=download&id=1VznH7ZZgWeVKEO9dkkCYI-huCf79GWg6",
            AppUpdater.driveFallbackUrlForDelta("arm64-v8a", delta),
        )
        assertNull(AppUpdater.driveFallbackUrlForDelta("x86_64", delta))
    }

    @Test
    fun manifestRacePolicy() {
        // Fast GitHub: no Drive traffic at all.
        assertFalse(AppUpdater.shouldStartDriveFallback(500, githubFinished = true, githubFailed = false))
        assertFalse(AppUpdater.shouldStartDriveFallback(3_999, githubFinished = false, githubFailed = false))
        // Slow GitHub: mirror starts after the head start.
        assertTrue(AppUpdater.shouldStartDriveFallback(4_000, githubFinished = false, githubFailed = false))
        assertTrue(AppUpdater.shouldStartDriveFallback(9_000, githubFinished = false, githubFailed = false))
        // Failed GitHub: mirror starts immediately.
        assertTrue(AppUpdater.shouldStartDriveFallback(100, githubFinished = true, githubFailed = true))

        // Newer Drive manifest accepted while GitHub still pending.
        assertTrue(AppUpdater.shouldAcceptDriveManifest(47, 46, githubFinished = false))
        // Not-newer Drive manifest may be a stale mirror: wait for GitHub.
        assertFalse(AppUpdater.shouldAcceptDriveManifest(46, 46, githubFinished = false))
        assertFalse(AppUpdater.shouldAcceptDriveManifest(45, 46, githubFinished = false))
        // Once GitHub finished (failed), whatever Drive says is accepted.
        assertTrue(AppUpdater.shouldAcceptDriveManifest(46, 46, githubFinished = true))
    }

    @Test
    fun downloadOrderFollowsManifestSource() {
        assertEquals(
            listOf(UpdateSource.GITHUB to ghApk, UpdateSource.DRIVE to driveApk),
            AppUpdater.orderedDownloadUrls(ghApk, driveApk, UpdateSource.GITHUB),
        )
        assertEquals(
            listOf(UpdateSource.DRIVE to driveApk, UpdateSource.GITHUB to ghApk),
            AppUpdater.orderedDownloadUrls(ghApk, driveApk, UpdateSource.DRIVE),
        )
        // Missing/invalid mirror -> single attempt, unchanged behaviour.
        assertEquals(
            listOf(UpdateSource.GITHUB to ghApk),
            AppUpdater.orderedDownloadUrls(ghApk, null, UpdateSource.GITHUB),
        )
        assertEquals(
            listOf(UpdateSource.GITHUB to ghApk),
            AppUpdater.orderedDownloadUrls(ghApk, "https://evil.example.com/a.apk", UpdateSource.DRIVE),
        )
        assertTrue(AppUpdater.orderedDownloadUrls(null, null, UpdateSource.GITHUB).isEmpty())
    }

    @Test
    fun retryGitHubOnlyAfterSlowAbortAndDriveFailure() {
        assertTrue(
            AppUpdater.shouldRetryGitHubAfterDriveFailure(
                UpdateSource.GITHUB, firstAbortedForSlowness = true,
                driveFailed = true, alreadyRetried = false,
            ),
        )
        assertFalse(
            AppUpdater.shouldRetryGitHubAfterDriveFailure(
                UpdateSource.GITHUB, firstAbortedForSlowness = false,
                driveFailed = true, alreadyRetried = false,
            ),
        )
        assertFalse(
            AppUpdater.shouldRetryGitHubAfterDriveFailure(
                UpdateSource.DRIVE, firstAbortedForSlowness = true,
                driveFailed = true, alreadyRetried = false,
            ),
        )
        assertFalse(
            AppUpdater.shouldRetryGitHubAfterDriveFailure(
                UpdateSource.GITHUB, firstAbortedForSlowness = true,
                driveFailed = true, alreadyRetried = true,
            ),
        )
    }

    @Test
    fun speedMonitorAbortsSlowAndStalledDownloads() {
        // Fast download: 1 MB in the first window -> never abort.
        val fast = AppUpdater.DownloadSpeedMonitor(startMs = 0)
        assertFalse(fast.shouldAbort(1_000, 200_000))
        assertFalse(fast.shouldAbort(8_000, 1_000_000))
        assertFalse(fast.shouldAbort(16_000, 2_000_000))

        // Slow download: 40 KB/s sustained -> abort once the 8s window fills.
        val slow = AppUpdater.DownloadSpeedMonitor(startMs = 0)
        assertFalse(slow.shouldAbort(4_000, 160_000))
        assertTrue(slow.shouldAbort(8_000, 320_000))

        // Exactly at the threshold (50 KB/s) is not aborted.
        val edge = AppUpdater.DownloadSpeedMonitor(startMs = 0)
        assertFalse(edge.shouldAbort(8_000, 50L * 1024 * 8))

        // Stall: bytes stop after 1s. The 8s slow window (0 B/s over the
        // window) fires before the 10s stall limit; either way it aborts.
        val stalled = AppUpdater.DownloadSpeedMonitor(startMs = 0)
        assertFalse(stalled.shouldAbort(1_000, 500_000))
        assertTrue(stalled.shouldAbort(9_000, 500_000))
        assertTrue(stalled.shouldAbort(11_000, 500_000))

        // No bytes at all (headers never arrive): slow-window abort at 8s.
        val dead = AppUpdater.DownloadSpeedMonitor(startMs = 0)
        assertFalse(dead.shouldAbort(7_999, 0))
        assertTrue(dead.shouldAbort(8_000, 0))

        // Last 5% of a known-size download is never aborted.
        val almost = AppUpdater.DownloadSpeedMonitor(startMs = 0)
        assertFalse(almost.shouldAbort(60_000, 960_000, totalBytes = 1_000_000))
    }

}
