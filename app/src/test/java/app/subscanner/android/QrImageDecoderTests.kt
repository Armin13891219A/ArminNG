package app.subscanner.android

import app.subscanner.android.core.QrImageDecoder
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrImageDecoderTests {

    private fun qrPixels(text: String, size: Int = 400): Triple<IntArray, Int, Int> {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                pixels[y * size + x] = if (matrix[x, y]) BLACK else WHITE
            }
        }
        return Triple(pixels, size, size)
    }

    @Test
    fun decodesGeneratedQr() {
        val payload = "vless://example-config-link"
        val (pixels, w, h) = qrPixels(payload)
        assertEquals(payload, QrImageDecoder.decode(pixels, w, h))
    }

    @Test
    fun decodesRotatedQr() {
        val payload = "https://example.com/subscription"
        val (pixels, w, h) = qrPixels(payload)
        // Rotate 90° twice (upside down) and three times (sideways).
        var rotated = QrImageDecoder.rotate90(pixels, w, h)
        rotated = QrImageDecoder.rotate90(rotated, h, w)
        assertEquals(payload, QrImageDecoder.decode(rotated, w, h))
        val sideways = QrImageDecoder.rotate90(rotated, w, h)
        assertEquals(payload, QrImageDecoder.decode(sideways, h, w))
    }

    @Test
    fun blankImageReturnsNull() {
        val pixels = IntArray(200 * 200) { WHITE }
        assertNull(QrImageDecoder.decode(pixels, 200, 200))
    }

    @Test
    fun invalidInputReturnsNull() {
        assertNull(QrImageDecoder.decode(IntArray(0), 0, 0))
        assertNull(QrImageDecoder.decode(IntArray(10), 100, 100))
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
