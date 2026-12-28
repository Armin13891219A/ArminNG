package app.subscanner.android.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Pure-Kotlin binary delta applier for exact byte-for-byte APK reconstruction.
 *
 * Format (`SSDLT1\n`):
 *   - 7 bytes magic: "SSDLT1\n"
 *   - int32 baseVersionCode
 *   - int32 targetVersionCode
 *   - 32 bytes baseSha256
 *   - 32 bytes targetSha256
 *   - int64 targetSize
 *   - GZIP stream of opcodes:
 *       0x00 = END
 *       0x01 = COPY (int64 offset, int32 length) from baseFile
 *       0x02 = ADD  (int32 length, byte[length] literal payload)
 */
object DeltaPatcher {

    private val MAGIC = "SSDLT1\n".toByteArray(Charsets.US_ASCII)
    private const val OP_END: Int = 0x00
    private const val OP_COPY: Int = 0x01
    private const val OP_ADD: Int = 0x02
    private const val MAX_TARGET_BYTES = 140L * 1024L * 1024L
    private const val MAX_OP_BYTES = 32 * 1024 * 1024

    data class DeltaHeader(
        val baseVersionCode: Int,
        val targetVersionCode: Int,
        val baseSha256Hex: String,
        val targetSha256Hex: String,
        val targetSize: Long,
    )

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    fun applyPatch(
        baseFile: File,
        patchFile: File,
        outputFile: File,
        expectedBaseSha256: String? = null,
        expectedTargetSha256: String? = null,
    ): DeltaHeader {
        return try {
            applyPatchInternal(baseFile, patchFile, outputFile, expectedBaseSha256, expectedTargetSha256)
        } catch (e: Exception) {
            // Never leave a partial/corrupt reconstruction behind for a
            // later step to mistake for a verified APK.
            runCatching { outputFile.delete() }
            throw e
        }
    }

    private fun applyPatchInternal(
        baseFile: File,
        patchFile: File,
        outputFile: File,
        expectedBaseSha256: String? = null,
        expectedTargetSha256: String? = null,
    ): DeltaHeader {
        if (!baseFile.exists() || !baseFile.isFile) {
            throw IOException("Base APK is missing or unreadable")
        }
        val actualBaseSha = sha256Hex(baseFile)
        if (!expectedBaseSha256.isNullOrBlank() && !actualBaseSha.equals(expectedBaseSha256.trim(), ignoreCase = true)) {
            throw IOException("Installed APK hash does not match delta base")
        }

        val header: DeltaHeader
        val targetDigest = MessageDigest.getInstance("SHA-256")
        var writtenTotal = 0L

        BufferedInputStream(FileInputStream(patchFile), 32 * 1024).use { rawIn ->
            val hdrIn = DataInputStream(rawIn)
            val magic = ByteArray(MAGIC.size)
            hdrIn.readFully(magic)
            if (!magic.contentEquals(MAGIC)) {
                throw IOException("Invalid delta patch header")
            }
            val baseCode = hdrIn.readInt()
            val targetCode = hdrIn.readInt()
            val baseShaBytes = ByteArray(32)
            val targetShaBytes = ByteArray(32)
            hdrIn.readFully(baseShaBytes)
            hdrIn.readFully(targetShaBytes)
            val targetSize = hdrIn.readLong()

            if (targetSize <= 0L || targetSize > MAX_TARGET_BYTES) {
                throw IOException("Invalid delta target size")
            }
            val baseShaHex = baseShaBytes.toHex()
            val targetShaHex = targetShaBytes.toHex()
            if (!actualBaseSha.equals(baseShaHex, ignoreCase = true)) {
                throw IOException("Installed APK does not match patch base hash")
            }
            if (!expectedTargetSha256.isNullOrBlank() && !targetShaHex.equals(expectedTargetSha256.trim(), ignoreCase = true)) {
                throw IOException("Delta target hash does not match manifest")
            }
            header = DeltaHeader(baseCode, targetCode, baseShaHex, targetShaHex, targetSize)

            RandomAccessFile(baseFile, "r").use { baseRaf ->
                val baseLen = baseRaf.length()
                BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
                    DataInputStream(GZIPInputStream(rawIn, 32 * 1024)).use { ops ->
                        val copyBuf = ByteArray(64 * 1024)
                        var done = false
                        while (!done) {
                            val op = ops.readUnsignedByte()
                            when (op) {
                                OP_END -> done = true
                                OP_COPY -> {
                                    val offset = ops.readLong()
                                    val len = ops.readInt()
                                    // Overflow-safe bounds: offset+len can wrap past
                                    // Long.MAX_VALUE for a crafted patch, so compare
                                    // against (baseLen - len) instead of summing.
                                    if (offset < 0L || len <= 0 || len > MAX_OP_BYTES || offset > baseLen - len) {
                                        throw IOException("Corrupt COPY instruction in delta patch")
                                    }
                                    if (len.toLong() > targetSize - writtenTotal) {
                                        throw IOException("Delta output exceeds declared target size")
                                    }
                                    baseRaf.seek(offset)
                                    var rem = len
                                    while (rem > 0) {
                                        val read = baseRaf.read(copyBuf, 0, minOf(copyBuf.size, rem))
                                        if (read <= 0) throw IOException("Unexpected EOF in base APK")
                                        out.write(copyBuf, 0, read)
                                        targetDigest.update(copyBuf, 0, read)
                                        rem -= read
                                        writtenTotal += read
                                    }
                                }
                                OP_ADD -> {
                                    val len = ops.readInt()
                                    if (len <= 0 || len > MAX_OP_BYTES) {
                                        throw IOException("Corrupt ADD instruction in delta patch")
                                    }
                                    if (len.toLong() > targetSize - writtenTotal) {
                                        throw IOException("Delta output exceeds declared target size")
                                    }
                                    var rem = len
                                    while (rem > 0) {
                                        val read = ops.read(copyBuf, 0, minOf(copyBuf.size, rem))
                                        if (read <= 0) throw IOException("Unexpected EOF in delta patch")
                                        out.write(copyBuf, 0, read)
                                        targetDigest.update(copyBuf, 0, read)
                                        rem -= read
                                        writtenTotal += read
                                    }
                                }
                                else -> throw IOException("Unknown delta opcode: $op")
                            }
                        }
                    }
                }
            }
        }

        if (writtenTotal != header.targetSize) {
            outputFile.delete()
            throw IOException("Reconstructed APK size mismatch")
        }
        val actualTargetSha = targetDigest.digest().toHex()
        if (!actualTargetSha.equals(header.targetSha256Hex, ignoreCase = true)) {
            outputFile.delete()
            throw IOException("Reconstructed APK SHA-256 verification failed")
        }
        return header
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
