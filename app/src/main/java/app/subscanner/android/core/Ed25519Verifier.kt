package app.subscanner.android.core

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Pure-Kotlin RFC 8032 Ed25519 signature verifier (zero external deps, API 24+).
 * Used to verify update manifest signatures offline against the pinned public key.
 */
object Ed25519Verifier {

    private val Q = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(Q))
        .mod(Q)
    private val I = BigInteger.valueOf(2).modPow(Q.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)), Q)
    private val TWO = BigInteger.valueOf(2)
    private val THREE = BigInteger.valueOf(3)
    private val FIVE = BigInteger.valueOf(5)
    private val EIGHT = BigInteger.valueOf(8)

    private val B: Point by lazy {
        val by = BigInteger.valueOf(4).multiply(FIVE.modInverse(Q)).mod(Q)
        val bx = recoverX(by)
        val p = Point(bx, by)
        if (p.x.testBit(0)) Point(Q.subtract(p.x).mod(Q), p.y) else p
    }

    private data class Point(val x: BigInteger, val y: BigInteger)

    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE)

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        return runCatching {
            val a = decodePoint(publicKey) ?: return false
            val rBytes = signature.copyOfRange(0, 32)
            val sBytes = signature.copyOfRange(32, 64)
            val r = decodePoint(rBytes) ?: return false
            val s = decodeLittleEndian(sBytes)
            if (s < BigInteger.ZERO || s >= L) return false

            val sha512 = MessageDigest.getInstance("SHA-512")
            sha512.update(rBytes)
            sha512.update(publicKey)
            sha512.update(message)
            val k = decodeLittleEndian(sha512.digest()).mod(L)

            val lhs = scalarMul(B, s)
            val rhs = pointAdd(r, scalarMul(a, k))
            lhs.x == rhs.x && lhs.y == rhs.y
        }.getOrDefault(false)
    }

    fun verifyHexKeyBase64Sig(pubKeyHex: String, message: ByteArray, sigBase64: String): Boolean {
        val cleanHex = pubKeyHex.trim().lowercase()
        if (cleanHex.length != 64) return false
        val pubBytes = runCatching {
            ByteArray(32) { i -> cleanHex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }.getOrNull() ?: return false
        val sigBytes = runCatching {
            java.util.Base64.getDecoder().decode(sigBase64.trim())
        }.getOrNull() ?: return false
        return verify(pubBytes, message, sigBytes)
    }

    private fun decodeLittleEndian(bytes: ByteArray): BigInteger {
        val be = ByteArray(bytes.size)
        for (i in bytes.indices) be[i] = bytes[bytes.size - 1 - i]
        return BigInteger(1, be)
    }

    private fun recoverX(y: BigInteger): BigInteger {
        val y2 = y.multiply(y).mod(Q)
        val num = y2.subtract(BigInteger.ONE).mod(Q)
        val den = D.multiply(y2).add(BigInteger.ONE).mod(Q)
        val xx = num.multiply(den.modPow(Q.subtract(TWO), Q)).mod(Q)
        var x = xx.modPow(Q.add(THREE).divide(EIGHT), Q)
        if (x.multiply(x).subtract(xx).mod(Q) != BigInteger.ZERO) {
            x = x.multiply(I).mod(Q)
        }
        if (x.multiply(x).subtract(xx).mod(Q) != BigInteger.ZERO) {
            throw IllegalArgumentException("Invalid Ed25519 point")
        }
        return x
    }

    private fun decodePoint(enc: ByteArray): Point? {
        if (enc.size != 32) return null
        val copy = enc.copyOf()
        val xBit = (copy[31].toInt() ushr 7) and 1
        copy[31] = (copy[31].toInt() and 0x7F).toByte()
        val y = decodeLittleEndian(copy)
        if (y >= Q) return null
        val x = runCatching { recoverX(y) }.getOrNull() ?: return null
        val adjustedX = if (x.testBit(0) != (xBit == 1)) {
            if (x == BigInteger.ZERO) return null
            Q.subtract(x)
        } else {
            x
        }
        return Point(adjustedX.mod(Q), y)
    }

    private fun pointAdd(p: Point, q: Point): Point {
        val x1y2 = p.x.multiply(q.y).mod(Q)
        val y1x2 = p.y.multiply(q.x).mod(Q)
        val x1x2 = p.x.multiply(q.x).mod(Q)
        val y1y2 = p.y.multiply(q.y).mod(Q)
        val t = D.multiply(x1x2).mod(Q).multiply(y1y2).mod(Q)

        val xNum = x1y2.add(y1x2).mod(Q)
        val xDen = BigInteger.ONE.add(t).mod(Q)
        val yNum = y1y2.add(x1x2).mod(Q)
        val yDen = BigInteger.ONE.subtract(t).mod(Q)

        val rx = xNum.multiply(xDen.modPow(Q.subtract(TWO), Q)).mod(Q)
        val ry = yNum.multiply(yDen.modPow(Q.subtract(TWO), Q)).mod(Q)
        return Point(rx, ry)
    }

    private fun scalarMul(p: Point, e: BigInteger): Point {
        var acc = IDENTITY
        var cur = p
        var k = e
        while (k > BigInteger.ZERO) {
            if (k.testBit(0)) acc = pointAdd(acc, cur)
            cur = pointAdd(cur, cur)
            k = k.shiftRight(1)
        }
        return acc
    }
}
