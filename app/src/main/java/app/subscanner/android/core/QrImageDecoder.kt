package app.subscanner.android.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer

/**
 * Decodes a QR code from raw ARGB pixels (e.g. a gallery image), trying all
 * four rotations so sideways/upside-down screenshots still work. Pure logic
 * (no Android types) so it is unit-testable; the UI layer loads/downscales
 * the bitmap and hands pixels here. Result feeds the same import pipeline
 * as camera QR.
 */
object QrImageDecoder {

    fun decode(pixels: IntArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 ||
            pixels.size.toLong() < width.toLong() * height.toLong()
        ) {
            return null
        }
        var current = pixels
        var w = width
        var h = height
        repeat(4) {
            decodeOnce(current, w, h)?.let { return it }
            val rotated = rotate90(current, w, h)
            current = rotated
            val tmp = w; w = h; h = tmp
        }
        return null
    }

    private fun decodeOnce(pixels: IntArray, width: Int, height: Int): String? {
        val source = RGBLuminanceSource(width, height, pixels)
        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.ALSO_INVERTED to true,
        )
        for (bitmap in listOf(
            BinaryBitmap(HybridBinarizer(source)),
            BinaryBitmap(GlobalHistogramBinarizer(source)),
        )) {
            val reader = MultiFormatReader().apply { setHints(hints) }
            val text = try {
                reader.decode(bitmap).text
            } catch (_: Throwable) {
                null
            }?.trim()?.ifEmpty { null }
            if (text != null) return text
        }
        return null
    }

    /** Rotates ARGB pixels 90° clockwise; result is height×width. */
    internal fun rotate90(pixels: IntArray, width: Int, height: Int): IntArray {
        val out = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                out[x * height + (height - 1 - y)] = pixels[y * width + x]
            }
        }
        return out
    }
}
