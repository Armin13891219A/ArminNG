package app.subscanner.android.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import app.subscanner.android.R
import app.subscanner.android.core.VpnStatus
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Bitmap art for the home-screen widget, drawn with the same design language
 * as the in-app UI: Material You dynamic color, the expressive rounded
 * polygon hero shape (profile changes with connection state, since widgets
 * cannot morph freely) and the signature wavy bar.
 */
object WidgetArt {

    // Bitmap/typeface caches: a Glance update renders three responsive
    // sizes, and re-drawing identical art + reloading the font each time
    // made renders slow enough to lag seconds behind the app (1.2.1).
    private val bitmapCache = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>): Boolean =
            size > 48
    }
    private val typefaceCache = HashMap<Int, android.graphics.Typeface?>()

    private fun cached(key: String, make: () -> Bitmap): Bitmap =
        synchronized(bitmapCache) { bitmapCache.getOrPut(key, make) }

    private fun typeface(context: Context, resId: Int): android.graphics.Typeface? =
        synchronized(typefaceCache) {
            if (resId !in typefaceCache) {
                typefaceCache[resId] = ResourcesCompat.getFont(context, resId)
            }
            typefaceCache[resId]
        }

    data class Palette(
        val surface: Int,
        val onSurface: Int,
        val muted: Int,
        val accent: Int,
        val accentContainer: Int,
        val onAccentContainer: Int,
        val green: Int,
        val amber: Int,
        val red: Int,
        val isDark: Boolean,
    )

    /** Expressive polygon profile per state: (lobes, depth) like ExpressiveShapes. */
    fun profileFor(status: VpnStatus): Pair<Int, Float> = when (status) {
        VpnStatus.CONNECTED -> 9 to 0.13f       // soft cookie
        VpnStatus.CONNECTING, VpnStatus.RECONNECTING -> 12 to 0.16f // sunny burst
        VpnStatus.ERROR -> 6 to 0.21f           // scallop
        VpnStatus.DISCONNECTED -> 4 to 0.18f    // clover / squircle
    }

    fun stateColor(palette: Palette, status: VpnStatus): Int = when (status) {
        VpnStatus.CONNECTED -> palette.green
        VpnStatus.CONNECTING, VpnStatus.RECONNECTING -> palette.amber
        VpnStatus.ERROR -> palette.red
        VpnStatus.DISCONNECTED -> palette.muted
    }

    /** Wavy-bar fill fraction: honest quality signal, never decorative-full. */
    fun waveFraction(status: VpnStatus, pingMs: Int): Float = when (status) {
        VpnStatus.CONNECTED -> when {
            pingMs in 1..159 -> 1f
            pingMs in 160..299 -> 0.66f
            pingMs >= 300 -> 0.4f
            else -> 0.8f
        }
        VpnStatus.CONNECTING, VpnStatus.RECONNECTING -> 0.45f
        VpnStatus.ERROR -> 0.15f
        VpnStatus.DISCONNECTED -> 0f
    }

    /**
     * Palette honoring the in-app settings (subscanner_prefs): theme_mode
     * DARK/LIGHT force the mode, SYSTEM follows the device night mode;
     * accent_preset overrides the Material You accent with the same preset
     * colors the app theme uses (ui/theme/Theme.kt). Surface/neutrals stay
     * on the system dynamic palette.
     */
    fun palette(context: Context, themeOverride: String? = null): Palette {
        val prefs = context.getSharedPreferences("subscanner_prefs", Context.MODE_PRIVATE)
        val systemNight = (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val night = when (themeOverride) {
            "light" -> false
            "dark" -> true
            else -> when (prefs.getString("theme_mode", "DARK")) {
                "LIGHT" -> false
                "SYSTEM" -> systemNight
                else -> true // DARK (app default) and any unknown value
            }
        }
        fun sys(id: Int, fallback: Int): Int =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getColor(id) else fallback
        val base = if (night) {
            Palette(
                surface = sys(android.R.color.system_neutral1_800, 0xFF1C1B1F.toInt()),
                onSurface = sys(android.R.color.system_neutral1_100, 0xFFE6E1E5.toInt()),
                muted = sys(android.R.color.system_neutral2_400, 0xFF938F99.toInt()),
                accent = sys(android.R.color.system_accent1_200, 0xFFA8C7FA.toInt()),
                accentContainer = sys(android.R.color.system_accent1_700, 0xFF0842A0.toInt()),
                onAccentContainer = sys(android.R.color.system_accent1_100, 0xFFD3E3FD.toInt()),
                green = 0xFF6DD58C.toInt(),
                amber = 0xFFFFC24B.toInt(),
                red = 0xFFFF8A80.toInt(),
                isDark = true,
            )
        } else {
            Palette(
                surface = sys(android.R.color.system_neutral1_50, 0xFFF4EFF4.toInt()),
                onSurface = sys(android.R.color.system_neutral1_900, 0xFF1C1B1F.toInt()),
                muted = sys(android.R.color.system_neutral2_600, 0xFF625B71.toInt()),
                accent = sys(android.R.color.system_accent1_600, 0xFF0B57D0.toInt()),
                accentContainer = sys(android.R.color.system_accent1_100, 0xFFD3E3FD.toInt()),
                onAccentContainer = sys(android.R.color.system_accent1_900, 0xFF062E6F.toInt()),
                green = 0xFF146C2E.toInt(),
                amber = 0xFF8A6100.toInt(),
                red = 0xFFB3261E.toInt(),
                isDark = false,
            )
        }
        // (accent, accentContainer, onAccentContainer) per preset, dark/light.
        val preset = when (prefs.getString("accent_preset", "MATERIAL_YOU")) {
            "BLUE" -> if (night) {
                Triple(0xFFA8C7FA.toInt(), 0xFF0842A0.toInt(), 0xFFD3E3FD.toInt())
            } else {
                Triple(0xFF0B57D0.toInt(), 0xFFD3E3FD.toInt(), 0xFF041E49.toInt())
            }
            "EMERALD" -> if (night) {
                Triple(0xFF6DD58C.toInt(), 0xFF0F5223.toInt(), 0xFFC4EED0.toInt())
            } else {
                Triple(0xFF146C2E.toInt(), 0xFFC4EED0.toInt(), 0xFF072711.toInt())
            }
            "VIOLET" -> if (night) {
                Triple(0xFFD0BCFF.toInt(), 0xFF4F378B.toInt(), 0xFFEADDFF.toInt())
            } else {
                Triple(0xFF6750A4.toInt(), 0xFFEADDFF.toInt(), 0xFF21005D.toInt())
            }
            "ROSE" -> if (night) {
                Triple(0xFFFF8FB1.toInt(), 0xFF7B1F43.toInt(), 0xFFFFD9E3.toInt())
            } else {
                Triple(0xFFB8295A.toInt(), 0xFFFFD9E3.toInt(), 0xFF3E001A.toInt())
            }
            "AMBER" -> if (night) {
                Triple(0xFFFCD34D.toInt(), 0xFF5A3F00.toInt(), 0xFFFFEAB3.toInt())
            } else {
                Triple(0xFF9A6700.toInt(), 0xFFFFEAB3.toInt(), 0xFF2D1B00.toInt())
            }
            "CYAN" -> if (night) {
                Triple(0xFF7AD7F0.toInt(), 0xFF004E5C.toInt(), 0xFFC2F0FC.toInt())
            } else {
                Triple(0xFF006879.toInt(), 0xFFC2F0FC.toInt(), 0xFF001F26.toInt())
            }
            "MONOCHROME" -> if (night) {
                Triple(0xFFF4F4F6.toInt(), 0xFF27272E.toInt(), 0xFFFAFAFC.toInt())
            } else {
                Triple(0xFF09090B.toInt(), 0xFFE6E6EC.toInt(), 0xFF09090B.toInt())
            }
            else -> null // MATERIAL_YOU / unknown: keep dynamic system accent
        } ?: return base
        return base.copy(
            accent = preset.first,
            accentContainer = preset.second,
            onAccentContainer = preset.third,
        )
    }

    /** Closed smooth rounded-polygon path, same polar harmonic as ExpressiveShapes. */
    fun polygonPath(cx: Float, cy: Float, radius: Float, lobes: Int, depth: Float, rotationRad: Float = 0f): Path {
        val samples = 96
        val xs = FloatArray(samples)
        val ys = FloatArray(samples)
        for (i in 0 until samples) {
            val theta = (i.toFloat() / samples) * (2f * PI.toFloat())
            val r = radius * (1f - depth * (0.5f - 0.5f * cos(lobes * theta)))
            val ang = theta + rotationRad
            xs[i] = cx + r * cos(ang)
            ys[i] = cy + r * sin(ang)
        }
        return Path().apply {
            moveTo((xs[samples - 1] + xs[0]) * 0.5f, (ys[samples - 1] + ys[0]) * 0.5f)
            for (i in 0 until samples) {
                val next = (i + 1) % samples
                quadTo(xs[i], ys[i], (xs[i] + xs[next]) * 0.5f, (ys[i] + ys[next]) * 0.5f)
            }
            close()
        }
    }

    /** Hero badge: expressive polygon in the state color with a power glyph. */
    fun heroBitmap(palette: Palette, status: VpnStatus, sizePx: Int = 216): Bitmap =
        cached("hero|$status|$sizePx|${palette.surface}|${stateColor(palette, status)}") {
            drawHero(palette, status, sizePx)
        }

    private fun drawHero(palette: Palette, status: VpnStatus, sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val color = stateColor(palette, status)
        val (lobes, depth) = profileFor(status)
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            alpha = if (status == VpnStatus.DISCONNECTED) 90 else 255
            style = Paint.Style.FILL
        }
        canvas.drawPath(polygonPath(cx, cy, sizePx * 0.48f, lobes, depth, rotationRad = -0.35f), fill)
        // Power glyph: arc + stem, in surface color for contrast.
        val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = palette.surface
            style = Paint.Style.STROKE
            strokeWidth = sizePx * 0.075f
            strokeCap = Paint.Cap.ROUND
        }
        val r = sizePx * 0.21f
        canvas.drawArc(RectF(cx - r, cy - r * 0.82f, cx + r, cy + r * 1.18f), -55f, 290f, false, glyph)
        canvas.drawLine(cx, cy - r * 1.25f, cx, cy - r * 0.15f, glyph)
        return bmp
    }

    /**
     * Text rendered to a bitmap with the bundled Vazirmatn font.
     * Glance/RemoteViews Text uses the launcher/system font, which broke
     * Persian shaping/look on device (Armin, 1.2.0) — bitmap text with
     * StaticLayout keeps correct Vazirmatn glyphs + bidi shaping.
     * Returns bitmap + its size in dp (rendered at 3x for sharpness).
     */
    fun textBitmap(
        context: Context,
        text: String,
        color: Int,
        sizeSp: Float,
        bold: Boolean = false,
    ): Pair<Bitmap, Pair<Float, Float>> {
        val density0 = context.resources.displayMetrics.density
        val cacheKey = "text|$text|$color|$sizeSp|$bold|$density0"
        synchronized(bitmapCache) { bitmapCache[cacheKey] }?.let { bmp ->
            return bmp to (bmp.width / (density0 * 3f) to bmp.height / (density0 * 3f))
        }
        val scale = 3f
        val density = context.resources.displayMetrics.density
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = sizeSp * density * scale
            typeface = typeface(
                context,
                if (bold) R.font.dastkhat_bold else R.font.dastkhat_medium,
            )
        }
        val widthPx = kotlin.math.ceil(
            Layout.getDesiredWidth(text, paint).toDouble(),
        ).toInt().coerceAtLeast(1) + (4 * scale).toInt()
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setMaxLines(1)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        val heightPx = layout.height.coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        layout.draw(Canvas(bmp))
        synchronized(bitmapCache) { bitmapCache[cacheKey] = bmp }
        return bmp to (widthPx / (density * scale) to heightPx / (density * scale))
    }

    /**
     * Single-line text bitmap ellipsized to [maxWidthDp] (1.5.1: the
     * Telegram widget drew full-width headline bitmaps that overflowed
     * and clipped on the home screen).
     */
    fun textBitmapFit(
        context: Context,
        text: String,
        color: Int,
        sizeSp: Float,
        bold: Boolean = false,
        maxWidthDp: Float,
    ): Pair<Bitmap, Pair<Float, Float>> {
        val density = context.resources.displayMetrics.density
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = sizeSp * density
            typeface = typeface(
                context,
                if (bold) R.font.dastkhat_bold else R.font.dastkhat_medium,
            )
        }
        val maxPx = maxWidthDp * density
        val fitted = if (paint.measureText(text) <= maxPx) {
            text
        } else {
            val ellipsis = "…"
            var end = paint.breakText(
                text, true, maxPx - paint.measureText(ellipsis), null,
            )
            if (end < 1) end = 1
            text.substring(0, end).trimEnd() + ellipsis
        }
        return textBitmap(context, fitted, color, sizeSp, bold)
    }

    /** Signature wavy bar: sine stroke, filled part in state color, rest muted. */
    fun waveBitmap(
        palette: Palette,
        status: VpnStatus,
        pingMs: Int,
        widthPx: Int = 480,
        heightPx: Int = 36,
    ): Bitmap = cached(
        "wave|$status|${waveFraction(status, pingMs)}|$widthPx|$heightPx|" +
            "${palette.muted}|${stateColor(palette, status)}",
    ) { drawWave(palette, status, pingMs, widthPx, heightPx) }

    private fun drawWave(
        palette: Palette,
        status: VpnStatus,
        pingMs: Int,
        widthPx: Int,
        heightPx: Int,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val fraction = waveFraction(status, pingMs)
        val color = stateColor(palette, status)
        val wavelength = widthPx / 6f
        val amplitude = heightPx * 0.30f
        val midY = heightPx / 2f
        fun wavePath(fromX: Float, toX: Float): Path {
            val path = Path()
            var x = fromX
            path.moveTo(x, midY + amplitude * sin(2f * PI.toFloat() * x / wavelength))
            while (x < toX) {
                x = minOf(x + 4f, toX)
                path.lineTo(x, midY + amplitude * sin(2f * PI.toFloat() * x / wavelength))
            }
            return path
        }
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = palette.muted
            alpha = 70
            style = Paint.Style.STROKE
            strokeWidth = heightPx * 0.22f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(wavePath(2f, widthPx - 2f), track)
        if (fraction > 0f) {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeWidth = heightPx * 0.22f
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawPath(wavePath(2f, 2f + (widthPx - 4f) * fraction), fillPaint)
        }
        return bmp
    }
}
