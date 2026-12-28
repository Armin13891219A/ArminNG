package app.subscanner.android.core

import java.io.ByteArrayOutputStream

/**
 * Pure-Kotlin RFC 4648 Base64 codec (standard + URL-safe, lenient whitespace).
 * Safe on Android API 24-35 AND pure JVM unit tests without requiring java.util.Base64 (API 26+)
 * or core library desugaring.
 */
object Base64Compat {

    private const val STD_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val DECODE_TABLE = IntArray(128) { -1 }.apply {
        for (i in STD_ALPHABET.indices) this[STD_ALPHABET[i].code] = i
        this['-'.code] = 62
        this['_'.code] = 63
    }

    fun encode(data: ByteArray, urlSafe: Boolean = false, pad: Boolean = true): String {
        if (data.isEmpty()) return ""
        val alphabet = if (urlSafe) URL_ALPHABET else STD_ALPHABET
        val out = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i++].toInt() and 0xFF
            val hasB1 = i < data.size
            val b1 = if (hasB1) data[i++].toInt() and 0xFF else 0
            val hasB2 = i < data.size
            val b2 = if (hasB2) data[i++].toInt() and 0xFF else 0

            out.append(alphabet[(b0 ushr 2) and 0x3F])
            out.append(alphabet[((b0 and 0x03) shl 4) or ((b1 ushr 4) and 0x0F)])
            if (hasB1) {
                out.append(alphabet[((b1 and 0x0F) shl 2) or ((b2 ushr 6) and 0x03)])
            } else if (pad) {
                out.append('=')
            }
            if (hasB2) {
                out.append(alphabet[b2 and 0x3F])
            } else if (pad) {
                out.append('=')
            }
        }
        return out.toString()
    }

    fun encodeUrlNoPad(data: ByteArray): String = encode(data, urlSafe = true, pad = false)

    fun decode(input: String): ByteArray {
        val out = ByteArrayOutputStream((input.length * 3) / 4 + 4)
        var acc = 0
        var bits = 0
        for (ch in input) {
            if (ch == '=') break
            if (ch.isWhitespace()) continue
            val code = ch.code
            if (code >= 128) throw IllegalArgumentException("Invalid Base64 character")
            val v = DECODE_TABLE[code]
            if (v < 0) throw IllegalArgumentException("Invalid Base64 character: $ch")
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    fun decodeLenient(input: String): ByteArray {
        val out = ByteArrayOutputStream((input.length * 3) / 4 + 4)
        var acc = 0
        var bits = 0
        for (ch in input) {
            if (ch == '=') break
            val code = ch.code
            if (code >= 128) continue
            val v = DECODE_TABLE[code]
            if (v < 0) continue
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }
}