package app.subscanner.android

import app.subscanner.android.core.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Release155Tests {
    private val pin = AppUpdater.PINNED_RELEASE_SIGNER_SHA256
    private fun sha(n: Int) = "%064x".format(n)

    private fun deltaJson(from: Int, primary: Boolean = false): String = """
        {"fromVersionCode":$from,"baseSha256":"${sha(from)}",
         "baseSignerSha256":"$pin",
         "url":"https://github.com/ArminDevA/ArminNG/releases/download/v1.5.5/ArminNg-arm64-v8a-v$from-to-v69.ssdelta",
         "sha256":"${sha(1000 + from)}","sizeBytes":${1000 + from},
         "driveFileId":"drive-$from",
         "driveUrl":"https://drive.google.com/uc?export=download&id=drive-$from",
         "primary":$primary}
    """.trimIndent()

    private fun manifestJson(deltas: String, legacy: String? = null): String = """
        {"versionCode":69,"versionName":"1.5.5","signerSha256":"$pin",
         "releaseNotes":"x","releaseUrl":"https://github.com/ArminDevA/ArminNG/releases/tag/v1.5.5",
         "apks":{"arm64-v8a":{
           "url":"https://github.com/ArminDevA/ArminNG/releases/download/v1.5.5/ArminNg-1.5.5-arm64-v8a-release.apk",
           "sha256":"${sha(69)}","sizeBytes":50000000,
           "deltas":[$deltas]${if (legacy != null) ",\"delta\":$legacy" else ""}
         }}}
    """.trimIndent()

    @Test
    fun parsesLastFiveAndSelectsExactInstalledVersion() {
        val json = manifestJson((64..68).joinToString(",") { deltaJson(it, it == 68) })
        val manifest = AppUpdater.parseManifest(json)!!
        val artifact = manifest.apks.getValue("arm64-v8a")
        assertEquals(listOf(64, 65, 66, 67, 68), artifact.deltas.map { it.fromVersionCode })
        assertTrue(artifact.deltas.last().primary)
        for (from in 64..68) {
            val selected = AppUpdater.selectMatchingDelta(
                artifact, from, sha(from), pin, pin,
            )
            assertNotNull(selected)
            assertEquals(from, selected!!.fromVersionCode)
            assertEquals("drive-$from", selected.driveFileId)
        }
        // Outside last-five window or wrong base -> full APK fallback.
        assertNull(AppUpdater.selectMatchingDelta(artifact, 63, sha(63), pin, pin))
        assertNull(AppUpdater.selectMatchingDelta(artifact, 66, sha(999), pin, pin))
        assertNull(AppUpdater.selectMatchingDelta(artifact, 66, sha(66), sha(1), pin))
        assertNull(AppUpdater.validateManifest(manifest, requirePinnedSigner = true))
    }

    @Test
    fun parsesLegacySingleDeltaObjectAndOldOneEntryList() {
        val legacyOnly = AppUpdater.parseManifest(
            manifestJson("", legacy = deltaJson(68, primary = true)),
        )!!
        assertEquals(
            listOf(68),
            legacyOnly.apks.getValue("arm64-v8a").deltas.map { it.fromVersionCode },
        )

        val oldList = AppUpdater.parseManifest(manifestJson(deltaJson(68)))!!
        assertEquals(1, oldList.apks.getValue("arm64-v8a").deltas.size)
    }

    @Test
    fun driveFallbackNeverUsesPrimaryStableIdForOlderDelta() {
        val manifest = AppUpdater.parseManifest(
            manifestJson((64..68).joinToString(",") { deltaJson(it, it == 68) }),
        )!!
        val deltas = manifest.apks.getValue("arm64-v8a").deltas
        assertTrue(
            AppUpdater.driveFallbackUrlForDelta("arm64-v8a", deltas.first())!!
                .contains("drive-64"),
        )
        val noDriveOlder = deltas.first().copy(driveUrl = null, driveFileId = null)
        assertNull(AppUpdater.driveFallbackUrlForDelta("arm64-v8a", noDriveOlder))
        val noDrivePrimary = deltas.last().copy(driveUrl = null, driveFileId = null)
        assertTrue(
            AppUpdater.driveFallbackUrlForDelta("arm64-v8a", noDrivePrimary)!!
                .contains(AppUpdater.DRIVE_DELTA_FILE_IDS.getValue("arm64-v8a")),
        )
    }

    @Test
    fun validationRejectsDuplicateOrFutureDelta() {
        val duplicate = AppUpdater.parseManifest(
            manifestJson(deltaJson(68) + "," + deltaJson(68)),
        )!!
        assertNotNull(AppUpdater.validateManifest(duplicate, requirePinnedSigner = true))
        val future = AppUpdater.parseManifest(manifestJson(deltaJson(69)))!!
        assertNotNull(AppUpdater.validateManifest(future, requirePinnedSigner = true))
    }
}
