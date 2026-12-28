package app.subscanner.android

import app.subscanner.android.core.ApkArtifact
import app.subscanner.android.core.AppUpdater
import app.subscanner.android.core.BackupManager
import app.subscanner.android.core.DeltaArtifact
import app.subscanner.android.core.DeltaPatcher
import app.subscanner.android.core.PrivateSub
import app.subscanner.android.core.ScanSettings
import app.subscanner.android.core.SignerInfo
import app.subscanner.android.core.UpdateManifest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

/** 1.3.0 audit fixes: updater fail-closed, backup v2/bounds, log sanitizer. */
class AuditFix130Tests {

    private val pin = AppUpdater.PINNED_RELEASE_SIGNER_SHA256
    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)
    private val shaC = "c".repeat(64)

    private fun manifest(
        signer: String = pin,
        apkSha: String = shaA,
        deltas: List<DeltaArtifact> = emptyList(),
    ) = UpdateManifest(
        versionCode = 45,
        versionName = "1.3.0",
        releaseNotes = "",
        releaseUrl = AppUpdater.RELEASES_URL,
        apks = mapOf(
            "arm64-v8a" to ApkArtifact(
                url = "https://github.com/Armin13891219A/ArminNG/releases/download/v1.3.0/a.apk",
                sha256 = apkSha,
                sizeBytes = 30_000_000L,
                deltas = deltas,
            ),
        ),
        signerSha256 = signer,
    )

    private fun delta(baseSigner: String) = DeltaArtifact(
        fromVersionCode = 44,
        baseSha256 = shaB,
        baseSignerSha256 = baseSigner,
        url = "https://github.com/Armin13891219A/ArminNG/releases/download/v1.3.0/d.ssdelta",
        sha256 = shaC,
        sizeBytes = 800_000L,
    )

    @Test
    fun selectArtifactNoAbiMatchReturnsNull() {
        val m = manifest()
        assertNull(AppUpdater.selectArtifact(m, arrayOf("x86_64", "x86")))
        assertNull(AppUpdater.selectArtifact(m, emptyArray()))
        assertEquals("arm64-v8a", AppUpdater.selectArtifact(m, arrayOf("arm64-v8a"))!!.first)
    }

    @Test
    fun deltaRequiresAllSignersPresentAndMatching() {
        val withSigner = manifest(deltas = listOf(delta(pin))).apks.getValue("arm64-v8a")
        assertNotNull(
            AppUpdater.selectMatchingDelta(withSigner, 44, shaB, pin, pin),
        )
        // Blank installed signer -> no delta.
        assertNull(AppUpdater.selectMatchingDelta(withSigner, 44, shaB, null, pin))
        assertNull(AppUpdater.selectMatchingDelta(withSigner, 44, shaB, "", pin))
        // Blank manifest signer -> no delta.
        assertNull(AppUpdater.selectMatchingDelta(withSigner, 44, shaB, pin, ""))
        // Blank delta baseSigner -> no delta.
        val blankBase = manifest(deltas = listOf(delta(""))).apks.getValue("arm64-v8a")
        assertNull(AppUpdater.selectMatchingDelta(blankBase, 44, shaB, pin, pin))
        // Mismatched signer -> no delta.
        assertNull(AppUpdater.selectMatchingDelta(withSigner, 44, shaB, shaA, pin))
    }

    @Test
    fun validateManifestEnforcesShaAndPinnedSigner() {
        assertNull(AppUpdater.validateManifest(manifest(), requirePinnedSigner = true))
        // Short / non-hex APK sha rejected.
        assertNotNull(
            AppUpdater.validateManifest(manifest(apkSha = "abcdef"), requirePinnedSigner = true),
        )
        assertNotNull(
            AppUpdater.validateManifest(manifest(apkSha = "z".repeat(64)), requirePinnedSigner = true),
        )
        // Wrong or blank signer rejected when pin required.
        assertNotNull(
            AppUpdater.validateManifest(manifest(signer = shaA), requirePinnedSigner = true),
        )
        assertNotNull(
            AppUpdater.validateManifest(manifest(signer = ""), requirePinnedSigner = true),
        )
        // Empty APK sha only tolerated for the debug unsigned fallback.
        assertNotNull(
            AppUpdater.validateManifest(manifest(apkSha = ""), requirePinnedSigner = false),
        )
        assertNull(
            AppUpdater.validateManifest(
                manifest(apkSha = "", signer = ""),
                requirePinnedSigner = false,
                allowEmptyApkSha = true,
            ),
        )
        // Malformed delta baseSigner rejected.
        assertNotNull(
            AppUpdater.validateManifest(
                manifest(deltas = listOf(delta("not-hex"))),
                requirePinnedSigner = true,
            ),
        )
    }

    @Test
    fun tagMustBindToManifestVersion() {
        val m = manifest()
        assertTrue(AppUpdater.isTagBoundToManifest("v1.3.0", m))
        assertFalse(AppUpdater.isTagBoundToManifest("1.3.0", m))
        assertFalse(AppUpdater.isTagBoundToManifest("v1.2.9", m))
        assertFalse(AppUpdater.isTagBoundToManifest("v1.3.0-beta", m))
    }

    @Test
    fun parseManifestDropsNonHexDeltaHashes() {
        val json = """
            {
              "versionCode": 45, "versionName": "1.3.0",
              "signerSha256": "$pin",
              "apks": {"arm64-v8a": {
                "url": "https://github.com/Armin13891219A/ArminNG/releases/download/v1.3.0/a.apk",
                "sha256": "$shaA", "sizeBytes": 30000000,
                "deltas": [{
                  "fromVersionCode": 44,
                  "baseSha256": "${"g".repeat(64)}",
                  "baseSignerSha256": "$pin",
                  "url": "https://github.com/Armin13891219A/ArminNG/releases/download/v1.3.0/d.ssdelta",
                  "sha256": "$shaC", "sizeBytes": 800000
                }]
              }}
            }
        """.trimIndent()
        val parsed = AppUpdater.parseManifest(json)!!
        assertTrue(parsed.apks.getValue("arm64-v8a").deltas.isEmpty())
        assertNull(AppUpdater.validateManifest(parsed, requirePinnedSigner = true))
    }

    @Test
    fun signerHexValidation() {
        assertTrue(SignerInfo.isValidSha256Hex(shaA))
        assertTrue(SignerInfo.isValidSha256Hex(pin.uppercase()))
        assertFalse(SignerInfo.isValidSha256Hex("a".repeat(63)))
        assertFalse(SignerInfo.isValidSha256Hex("g".repeat(64)))
        assertFalse(SignerInfo.isValidSha256Hex(""))
        assertFalse(SignerInfo.isValidSha256Hex(null))
    }

    @Test
    fun backupRoundTripWithImportedFilesIsV2() {
        val payload = BackupManager.BackupPayload(
            linksText = "",
            privateSubs = emptyList(),
            pinnedNodes = emptyList(),
            settings = ScanSettings(),
            importedFiles = listOf(
                BackupManager.ImportedSourceBackup(
                    name = "my-configs.txt",
                    configsText = "vless://11111111-1111-1111-1111-111111111111@example.com:443#DE",
                ),
                BackupManager.ImportedSourceBackup(name = "second.txt", configsText = "trojan://pw@example.com:443#NL"),
            ),
        )
        val encrypted = BackupManager.exportEncrypted(payload, "passphrase-1", 45, "1.3.0", iterations = 10_000)
        assertEquals(2, JSONObject(encrypted).getInt("formatVersion"))
        val restored = BackupManager.importEncrypted(encrypted, "passphrase-1")
        assertEquals(payload.importedFiles, restored.importedFiles)
    }

    @Test
    fun backupWithoutImportedFilesStaysV1AndRestoresEmpty() {
        val payload = BackupManager.BackupPayload(
            linksText = "",
            privateSubs = emptyList(),
            pinnedNodes = emptyList(),
            settings = ScanSettings(),
        )
        val encrypted = BackupManager.exportEncrypted(payload, "passphrase-1", 45, "1.3.0", iterations = 10_000)
        // v1 envelope: restorable by older builds, decodes with no imported files.
        assertEquals(1, JSONObject(encrypted).getInt("formatVersion"))
        val restored = BackupManager.importEncrypted(encrypted, "passphrase-1")
        assertTrue(restored.importedFiles.isEmpty())
    }

    @Test
    fun backupRestoreBoundsRejectFloods() {
        val manySubs = BackupManager.BackupPayload(
            linksText = "",
            privateSubs = (1..201).map { i ->
                PrivateSub(id = "s$i", name = "sub$i", url = "https://example.com/sub/$i")
            },
            pinnedNodes = emptyList(),
            settings = ScanSettings(),
        )
        val encrypted = BackupManager.exportEncrypted(manySubs, "passphrase-1", 45, "1.3.0", iterations = 10_000)
        try {
            BackupManager.importEncrypted(encrypted, "passphrase-1")
            fail("oversized subscription count must be rejected")
        } catch (e: BackupManager.BackupException) {
            assertEquals(BackupManager.BackupError.CORRUPT_FILE, e.error)
        }

        // A single oversized imported file is skipped, not restored.
        val bigFile = BackupManager.BackupPayload(
            linksText = "",
            privateSubs = emptyList(),
            pinnedNodes = emptyList(),
            settings = ScanSettings(),
            importedFiles = listOf(
                BackupManager.ImportedSourceBackup("big.txt", "x".repeat(2 * 1024 * 1024 + 1)),
            ),
        )
        val enc2 = BackupManager.exportEncrypted(bigFile, "passphrase-1", 45, "1.3.0", iterations = 10_000)
        assertTrue(BackupManager.importEncrypted(enc2, "passphrase-1").importedFiles.isEmpty())
    }

    @Test
    fun sanitizerRedactsUrlPathUserinfoAuthAndMoreSchemes() {
        val raw = "GET https://panel.example.com/sub/SECRETTOKEN123?x=1#frag " +
            "via https://user:hunter2@proxy.example.com:8080/path " +
            "Authorization: Basic dXNlcjpwYXNz " +
            "tuic://uuid:pass@host.example.com:443 " +
            "socks5://user:pass@127.0.0.1:1080 " +
            "ssr://abcdef cookie=sessionsecret"
        val clean = BackupManager.sanitizeLogMessage(raw)
        assertFalse(clean.contains("SECRETTOKEN123"))
        assertFalse(clean.contains("hunter2"))
        assertFalse(clean.contains("dXNlcjpwYXNz"))
        assertFalse(clean.contains("tuic://"))
        assertFalse(clean.contains("socks5://"))
        assertFalse(clean.contains("ssr://"))
        assertFalse(clean.contains("sessionsecret"))
        assertTrue(clean.contains("https://panel.example.com/[REDACTED_PATH]"))
        assertTrue(clean.contains("Authorization: [REDACTED]"))
    }

    @Test
    fun deltaCopyOffsetOverflowRejectedAndOutputRemoved() {
        val dir = Files.createTempDirectory("delta-overflow").toFile()
        try {
            val base = File(dir, "base.apk").apply { writeBytes(ByteArray(1024) { 1 }) }
            val baseSha = DeltaPatcher.sha256Hex(base)
            fun hexToBytes(hex: String) = ByteArray(hex.length / 2) { i ->
                hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            val ops = ByteArrayOutputStream()
            GZIPOutputStream(ops).use { gz ->
                DataOutputStream(gz).apply {
                    writeByte(0x01) // COPY
                    writeLong(Long.MAX_VALUE - 10) // offset: offset+len would overflow
                    writeInt(100)
                    writeByte(0x00) // END
                    flush()
                }
            }
            val patch = File(dir, "patch.ssdelta")
            DataOutputStream(patch.outputStream()).apply {
                write("SSDLT1\n".toByteArray(Charsets.US_ASCII))
                writeInt(44)
                writeInt(45)
                write(hexToBytes(baseSha))
                write(hexToBytes(shaA))
                writeLong(100L)
                write(ops.toByteArray())
                close()
            }
            val out = File(dir, "out.apk")
            try {
                DeltaPatcher.applyPatch(base, patch, out, expectedBaseSha256 = baseSha)
                fail("overflowing COPY must be rejected")
            } catch (expected: IOException) {
                // expected
            }
            assertFalse("partial output must be removed", out.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
