package app.subscanner.android.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest

/**
 * Computes and compares APK signing certificate SHA-256 fingerprints across API 24..35.
 */
object SignerInfo {

    fun getInstalledSignerSha256(context: Context): String? {
        return runCatching {
            val pm = context.packageManager
            val pkg = context.packageName
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val info = pm.getPackageInfo(pkg, flags)
            extractFirstCertSha256(info)
        }.getOrNull()
    }

    fun getArchiveSignerSha256(context: Context, apkFile: File): String? {
        return runCatching {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val info = pm.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return null
            extractFirstCertSha256(info)
        }.getOrNull()
    }

    private fun extractFirstCertSha256(info: android.content.pm.PackageInfo): String? {
        val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = info.signingInfo ?: return null
            // signingCertificateHistory is ordered oldest -> newest; lastOrNull() is the active rotated cert
            if (si.hasMultipleSigners()) si.apkContentsSigners?.firstOrNull()?.toByteArray()
            else si.signingCertificateHistory?.lastOrNull()?.toByteArray()
                ?: si.apkContentsSigners?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.firstOrNull()?.toByteArray()
        } ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(sigBytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** True only for exactly 64 hex chars (a SHA-256 digest in hex form). */
    fun isValidSha256Hex(value: String?): Boolean {
        val clean = value?.trim() ?: return false
        return clean.length == 64 && clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    fun formatColonFingerprint(sha256Hex: String?): String {
        val clean = sha256Hex?.trim()?.lowercase()?.takeIf { isValidSha256Hex(it) } ?: return "—"
        return clean.chunked(2).joinToString(":") { it.uppercase() }
    }

    fun shortFingerprint(sha256Hex: String?): String {
        val clean = sha256Hex?.trim()?.uppercase()
            ?.takeIf { it.length >= 16 && it.all { c -> c in '0'..'9' || c in 'A'..'F' } } ?: return "—"
        return "${clean.take(8)}…${clean.takeLast(8)}"
    }
}
