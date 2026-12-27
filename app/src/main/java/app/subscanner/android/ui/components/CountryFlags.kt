package app.subscanner.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.subscanner.android.ui.theme.LocalSubColors
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val FLAG_WHITE = Color(0xFFFFFFFF)
private val FLAG_BLACK = Color(0xFF111114)
private val FLAG_RED = Color(0xFFD52B1E)
private val FLAG_RED_SOFT = Color(0xFFDC143C)
private val FLAG_BLUE = Color(0xFF0039A6)
private val FLAG_BLUE_DARK = Color(0xFF002868)
private val FLAG_BLUE_SKY = Color(0xFF3A75C4)
private val FLAG_BLUE_NORDIC = Color(0xFF005293)
private val FLAG_YELLOW = Color(0xFFFFCE00)
private val FLAG_GOLD = Color(0xFFFECC00)
private val FLAG_GREEN = Color(0xFF009639)
private val FLAG_GREEN_DARK = Color(0xFF006847)
private val FLAG_ORANGE = Color(0xFFFF7900)
private val FLAG_SAFFRON = Color(0xFFFF9933)
private val FLAG_MAROON = Color(0xFF8D1B3D)

private val SUPPORTED_VECTOR_FLAGS = setOf(
    "US", "DE", "NL", "GB", "UK", "FR", "SE", "FI", "CH", "CA", "JP", "SG", "TR",
    "PL", "AT", "BE", "IT", "ES", "PT", "IE", "DK", "NO", "CZ", "RO", "BG", "HU",
    "UA", "RU", "IL", "AE", "IN", "HK", "KR", "TW", "AU", "BR", "MX", "AR", "GR",
    "LU", "SK", "SI", "EE", "LV", "LT", "IS", "MD", "RS", "KZ", "AZ", "AM", "GE",
    "IR", "ZA", "ID", "TH", "VN", "MY", "PH", "NZ", "CL", "CO", "EG", "SA", "QA",
    "BH", "KW", "OM", "BD", "PK", "CN",
)

fun hasVectorFlag(code: String): Boolean {
    val clean = code.trim().uppercase(Locale.US)
    return clean in SUPPORTED_VECTOR_FLAGS
}

/**
 * Renders a crisp vector national flag (zero emoji, zero external assets, offline-safe)
 * clipped inside a clean circle with a subtle hairline border for Light/Dark theme legibility.
 */
@Composable
fun VectorCountryFlag(
    code: String,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    highlighted: Boolean = false,
    fallbackBg: Color = LocalSubColors.current.surfaceElevated,
) {
    val c = LocalSubColors.current
    val clean = code.trim().uppercase(Locale.US).let { if (it == "UK") "GB" else it }

    if (!hasVectorFlag(clean)) {
        val label = if (clean.length == 2 && clean.all { it in 'A'..'Z' }) clean else "GL"
        val fontSize = (size.value * 0.34f).coerceIn(10f, 15f).sp
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(if (highlighted) c.primaryPill else fallbackBg),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = if (highlighted) c.primaryPillInk else c.inkPrimary,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
            )
        }
        return
    }

    val ringColor = if (highlighted) c.statusGreen else c.hairline
    val ringWidth = if (highlighted) 1.5.dp else 0.75.dp

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .border(ringWidth, ringColor, CircleShape),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawFlagArt(clean)
        }
    }
}

private fun DrawScope.hStripes(c1: Color, c2: Color) = drawHStripes(c1, c2)
private fun DrawScope.hStripes(c1: Color, c2: Color, c3: Color) = drawHStripes(c1, c2, c3)
private fun DrawScope.hStripes(c1: Color, c2: Color, c3: Color, c4: Color) = drawHStripes(c1, c2, c3, c4)
private fun DrawScope.hStripes(c1: Color, c2: Color, c3: Color, c4: Color, c5: Color) = drawHStripes(c1, c2, c3, c4, c5)
private fun DrawScope.hStripes(c1: Color, c2: Color, c3: Color, c4: Color, c5: Color, c6: Color) = drawHStripes(c1, c2, c3, c4, c5, c6)

private fun DrawScope.drawHStripes(c1: Color, c2: Color, c3: Color? = null, c4: Color? = null, c5: Color? = null, c6: Color? = null) {
    val count = when {
        c6 != null -> 6
        c5 != null -> 5
        c4 != null -> 4
        c3 != null -> 3
        else -> 2
    }
    val sh = size.height / count
    drawRect(c1, Offset(0f, 0f), Size(size.width, sh + 1f))
    drawRect(c2, Offset(0f, sh), Size(size.width, sh + 1f))
    if (c3 != null) drawRect(c3, Offset(0f, sh * 2f), Size(size.width, sh + 1f))
    if (c4 != null) drawRect(c4, Offset(0f, sh * 3f), Size(size.width, sh + 1f))
    if (c5 != null) drawRect(c5, Offset(0f, sh * 4f), Size(size.width, sh + 1f))
    if (c6 != null) drawRect(c6, Offset(0f, sh * 5f), Size(size.width, sh + 1f))
}

private fun DrawScope.vStripes(c1: Color, c2: Color, c3: Color) {
    val sw = size.width / 3f
    drawRect(c1, Offset(0f, 0f), Size(sw + 1f, size.height))
    drawRect(c2, Offset(sw, 0f), Size(sw + 1f, size.height))
    drawRect(c3, Offset(sw * 2f, 0f), Size(sw + 1f, size.height))
}

private fun DrawScope.nordicCross(bg: Color, cross: Color, inner: Color? = null) {
    val w = size.width
    val h = size.height
    drawRect(bg)
    val cx = w * 0.38f
    val cy = h * 0.50f
    val t = h * 0.22f
    drawRect(cross, Offset(0f, cy - t / 2f), Size(w, t))
    drawRect(cross, Offset(cx - t / 2f, 0f), Size(t, h))
    if (inner != null) {
        val ti = h * 0.11f
        drawRect(inner, Offset(0f, cy - ti / 2f), Size(w, ti))
        drawRect(inner, Offset(cx - ti / 2f, 0f), Size(ti, h))
    }
}

private fun DrawScope.leftTriangle(color: Color, tipFrac: Float = 0.50f) {
    val p = Path().apply {
        moveTo(0f, 0f)
        lineTo(size.width * tipFrac, size.height * 0.5f)
        lineTo(0f, size.height)
        close()
    }
    drawPath(p, color)
}

private fun DrawScope.drawStar(cx: Float, cy: Float, outerR: Float, color: Color) {
    val innerR = outerR * 0.38f
    val p = Path()
    for (i in 0 until 10) {
        val r = if (i % 2 == 0) outerR else innerR
        val angle = (-90.0 + i * 36.0) * (PI / 180.0)
        val x = cx + (cos(angle) * r).toFloat()
        val y = cy + (sin(angle) * r).toFloat()
        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
    }
    p.close()
    drawPath(p, color)
}

private fun DrawScope.drawUnionJackCorner(w: Float, h: Float) {
    val cw = w * 0.52f
    val ch = h * 0.52f
    drawRect(FLAG_BLUE_DARK, Offset.Zero, Size(cw, ch))
    drawLine(FLAG_WHITE, Offset(0f, 0f), Offset(cw, ch), strokeWidth = ch * 0.22f)
    drawLine(FLAG_WHITE, Offset(cw, 0f), Offset(0f, ch), strokeWidth = ch * 0.22f)
    drawLine(FLAG_RED, Offset(0f, 0f), Offset(cw, ch), strokeWidth = ch * 0.10f)
    drawLine(FLAG_RED, Offset(cw, 0f), Offset(0f, ch), strokeWidth = ch * 0.10f)
    drawRect(FLAG_WHITE, Offset(0f, ch * 0.36f), Size(cw, ch * 0.28f))
    drawRect(FLAG_WHITE, Offset(cw * 0.36f, 0f), Size(cw * 0.28f, ch))
    drawRect(FLAG_RED, Offset(0f, ch * 0.42f), Size(cw, ch * 0.16f))
    drawRect(FLAG_RED, Offset(cw * 0.42f, 0f), Size(cw * 0.16f, ch))
}

private fun DrawScope.drawFlagArt(code: String) {
    val w = size.width
    val h = size.height
    when (code) {
        "US" -> {
            val stripes = 13
            val sh = h / stripes
            for (i in 0 until stripes) {
                drawRect(if (i % 2 == 0) Color(0xFFB22234) else FLAG_WHITE, Offset(0f, i * sh), Size(w, sh + 1f))
            }
            val cw = w * 0.48f
            val ch = sh * 7f
            drawRect(Color(0xFF3C3B6E), Offset.Zero, Size(cw, ch))
            val r = (w * 0.022f).coerceAtLeast(1f)
            for (row in 0 until 4) {
                for (col in 0 until 5) {
                    val sx = cw * (0.14f + col * 0.18f)
                    val sy = ch * (0.18f + row * 0.21f)
                    drawCircle(FLAG_WHITE, radius = r, center = Offset(sx, sy))
                }
            }
        }
        "DE" -> hStripes(FLAG_BLACK, Color(0xFFDD0000), FLAG_YELLOW)
        "NL" -> hStripes(Color(0xFFAE1C28), FLAG_WHITE, Color(0xFF21468B))
        "LU" -> hStripes(Color(0xFFEF3340), FLAG_WHITE, Color(0xFF00A3E0))
        "FR" -> vStripes(Color(0xFF002395), FLAG_WHITE, Color(0xFFED2939))
        "IT" -> vStripes(Color(0xFF009246), FLAG_WHITE, Color(0xFFCE2B37))
        "IE" -> vStripes(Color(0xFF169B62), FLAG_WHITE, FLAG_ORANGE)
        "BE" -> vStripes(FLAG_BLACK, Color(0xFFFDDA24), Color(0xFFEF3340))
        "RO" -> vStripes(Color(0xFF002B7F), Color(0xFFFCD116), Color(0xFFCE1126))
        "MD" -> {
            vStripes(Color(0xFF003DA5), Color(0xFFFFD200), Color(0xFFCC092F))
            drawCircle(Color(0xFF7A4B2A), radius = w * 0.08f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "RU" -> hStripes(FLAG_WHITE, FLAG_BLUE, FLAG_RED)
        "UA" -> hStripes(Color(0xFF0057B7), Color(0xFFFFD700))
        "AT" -> hStripes(Color(0xFFED2939), FLAG_WHITE, Color(0xFFED2939))
        "BG" -> hStripes(FLAG_WHITE, Color(0xFF00966E), Color(0xFFD62612))
        "HU" -> hStripes(Color(0xFFCE2939), FLAG_WHITE, Color(0xFF477050))
        "EE" -> hStripes(Color(0xFF0072CE), FLAG_BLACK, FLAG_WHITE)
        "LV" -> hStripes(Color(0xFF9E3039), Color(0xFF9E3039), FLAG_WHITE, Color(0xFF9E3039), Color(0xFF9E3039))
        "LT" -> hStripes(Color(0xFFFDB913), Color(0xFF006A44), Color(0xFFC1272D))
        "PL" -> hStripes(FLAG_WHITE, FLAG_RED_SOFT)
        "ID" -> hStripes(Color(0xFFCE1126), FLAG_WHITE)
        "ES" -> hStripes(Color(0xFFAA151B), Color(0xFFF1BF00), Color(0xFFF1BF00), Color(0xFFAA151B))
        "CO" -> hStripes(Color(0xFFFCD116), Color(0xFFFCD116), Color(0xFF003893), Color(0xFFCE1126))
        "AM" -> hStripes(Color(0xFFD90012), Color(0xFF0033A0), Color(0xFFF2A800))
        "AZ" -> {
            hStripes(Color(0xFF0092BC), Color(0xFFE4002B), Color(0xFF00AF66))
            drawCircle(FLAG_WHITE, radius = h * 0.11f, center = Offset(w * 0.48f, h * 0.5f))
            drawCircle(Color(0xFFE4002B), radius = h * 0.088f, center = Offset(w * 0.515f, h * 0.5f))
        }
        "IR" -> {
            hStripes(Color(0xFF239F40), FLAG_WHITE, Color(0xFFDA0000))
            drawCircle(Color(0xFFDA0000), radius = h * 0.09f, center = Offset(w * 0.5f, h * 0.5f))
            drawCircle(FLAG_WHITE, radius = h * 0.055f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "EG" -> {
            hStripes(Color(0xFFCE1126), FLAG_WHITE, FLAG_BLACK)
            drawCircle(Color(0xFFC09300), radius = h * 0.08f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "AR" -> {
            hStripes(Color(0xFF74ACDF), FLAG_WHITE, Color(0xFF74ACDF))
            drawCircle(Color(0xFFF6B40E), radius = h * 0.10f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "SE" -> nordicCross(FLAG_BLUE_NORDIC, FLAG_GOLD)
        "FI" -> nordicCross(FLAG_WHITE, Color(0xFF003580))
        "DK" -> nordicCross(Color(0xFFC60C30), FLAG_WHITE)
        "NO" -> nordicCross(Color(0xFFBA0C2F), FLAG_WHITE, Color(0xFF00205B))
        "IS" -> nordicCross(Color(0xFF02529C), FLAG_WHITE, Color(0xFFDC1E35))
        "CH" -> {
            drawRect(Color(0xFFFF0000))
            drawRect(FLAG_WHITE, Offset(w * 0.41f, h * 0.22f), Size(w * 0.18f, h * 0.56f))
            drawRect(FLAG_WHITE, Offset(w * 0.22f, h * 0.41f), Size(w * 0.56f, h * 0.18f))
        }
        "GB" -> {
            drawRect(FLAG_BLUE_DARK)
            drawLine(FLAG_WHITE, Offset(0f, 0f), Offset(w, h), strokeWidth = h * 0.20f)
            drawLine(FLAG_WHITE, Offset(w, 0f), Offset(0f, h), strokeWidth = h * 0.20f)
            drawLine(Color(0xFFC8102E), Offset(0f, 0f), Offset(w, h), strokeWidth = h * 0.09f)
            drawLine(Color(0xFFC8102E), Offset(w, 0f), Offset(0f, h), strokeWidth = h * 0.09f)
            drawRect(FLAG_WHITE, Offset(0f, h * 0.37f), Size(w, h * 0.26f))
            drawRect(FLAG_WHITE, Offset(w * 0.37f, 0f), Size(w * 0.26f, h))
            drawRect(Color(0xFFC8102E), Offset(0f, h * 0.42f), Size(w, h * 0.16f))
            drawRect(Color(0xFFC8102E), Offset(w * 0.42f, 0f), Size(w * 0.16f, h))
        }
        "GE" -> {
            drawRect(FLAG_WHITE)
            drawRect(Color(0xFFFF0000), Offset(0f, h * 0.42f), Size(w, h * 0.16f))
            drawRect(Color(0xFFFF0000), Offset(w * 0.42f, 0f), Size(w * 0.16f, h))
            for ((cx, cy) in listOf(0.22f to 0.22f, 0.78f to 0.22f, 0.22f to 0.78f, 0.78f to 0.78f)) {
                drawRect(Color(0xFFFF0000), Offset(w * (cx - 0.06f), h * (cy - 0.02f)), Size(w * 0.12f, h * 0.04f))
                drawRect(Color(0xFFFF0000), Offset(w * (cx - 0.02f), h * (cy - 0.06f)), Size(w * 0.04f, h * 0.12f))
            }
        }
        "CA" -> {
            drawRect(FLAG_WHITE)
            drawRect(Color(0xFFFF0000), Offset.Zero, Size(w * 0.26f, h))
            drawRect(Color(0xFFFF0000), Offset(w * 0.74f, 0f), Size(w * 0.26f, h))
            drawStar(w * 0.50f, h * 0.50f, h * 0.20f, Color(0xFFFF0000))
        }
        "JP" -> {
            drawRect(FLAG_WHITE)
            drawCircle(Color(0xFFBC002D), radius = h * 0.28f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "BD" -> {
            drawRect(Color(0xFF006A4E))
            drawCircle(Color(0xFFF42A41), radius = h * 0.28f, center = Offset(w * 0.45f, h * 0.5f))
        }
        "KR" -> {
            drawRect(FLAG_WHITE)
            val r = h * 0.24f
            drawArc(Color(0xFFCD2E3A), startAngle = 180f, sweepAngle = 180f, useCenter = true, topLeft = Offset(w * 0.5f - r, h * 0.5f - r), size = Size(r * 2f, r * 2f))
            drawArc(Color(0xFF0047A0), startAngle = 0f, sweepAngle = 180f, useCenter = true, topLeft = Offset(w * 0.5f - r, h * 0.5f - r), size = Size(r * 2f, r * 2f))
            drawCircle(Color(0xFFCD2E3A), radius = r * 0.5f, center = Offset(w * 0.5f - r * 0.5f, h * 0.5f))
            drawCircle(Color(0xFF0047A0), radius = r * 0.5f, center = Offset(w * 0.5f + r * 0.5f, h * 0.5f))
        }
        "TR" -> {
            drawRect(Color(0xFFE30A17))
            drawCircle(FLAG_WHITE, radius = h * 0.24f, center = Offset(w * 0.42f, h * 0.5f))
            drawCircle(Color(0xFFE30A17), radius = h * 0.19f, center = Offset(w * 0.47f, h * 0.5f))
            drawStar(w * 0.67f, h * 0.50f, h * 0.11f, FLAG_WHITE)
        }
        "SG" -> {
            hStripes(Color(0xFFEF3340), FLAG_WHITE)
            drawCircle(FLAG_WHITE, radius = h * 0.16f, center = Offset(w * 0.34f, h * 0.26f))
            drawCircle(Color(0xFFEF3340), radius = h * 0.135f, center = Offset(w * 0.38f, h * 0.26f))
            drawCircle(FLAG_WHITE, radius = h * 0.03f, center = Offset(w * 0.44f, h * 0.21f))
            drawCircle(FLAG_WHITE, radius = h * 0.03f, center = Offset(w * 0.48f, h * 0.29f))
            drawCircle(FLAG_WHITE, radius = h * 0.03f, center = Offset(w * 0.41f, h * 0.32f))
        }
        "CZ" -> {
            hStripes(FLAG_WHITE, Color(0xFFD7141A))
            leftTriangle(Color(0xFF11457E), 0.52f)
        }
        "SK" -> {
            hStripes(FLAG_WHITE, Color(0xFF0B4EA2), Color(0xFFEE1C25))
            drawCircle(Color(0xFFEE1C25), radius = h * 0.16f, center = Offset(w * 0.34f, h * 0.48f))
            drawRect(FLAG_WHITE, Offset(w * 0.32f, h * 0.38f), Size(w * 0.04f, h * 0.18f))
            drawRect(FLAG_WHITE, Offset(w * 0.27f, h * 0.44f), Size(w * 0.14f, h * 0.04f))
        }
        "SI" -> {
            hStripes(FLAG_WHITE, Color(0xFF005DA4), Color(0xFFED1C24))
            drawCircle(Color(0xFF005DA4), radius = h * 0.11f, center = Offset(w * 0.32f, h * 0.33f))
        }
        "RS" -> {
            hStripes(Color(0xFFC6363C), Color(0xFF0C4076), FLAG_WHITE)
            drawRect(Color(0xFFC6363C), Offset(w * 0.26f, h * 0.34f), Size(w * 0.16f, h * 0.26f))
        }
        "AE" -> {
            hStripes(FLAG_GREEN, FLAG_WHITE, FLAG_BLACK)
            drawRect(Color(0xFFFF0000), Offset.Zero, Size(w * 0.28f, h))
        }
        "KW" -> {
            hStripes(Color(0xFF007A3D), FLAG_WHITE, Color(0xFFCE1126))
            val p = Path().apply {
                moveTo(0f, 0f)
                lineTo(w * 0.28f, h * 0.33f)
                lineTo(w * 0.28f, h * 0.67f)
                lineTo(0f, h)
                close()
            }
            drawPath(p, FLAG_BLACK)
        }
        "OM" -> {
            hStripes(FLAG_WHITE, Color(0xFFDB161B), Color(0xFF008000))
            drawRect(Color(0xFFDB161B), Offset.Zero, Size(w * 0.28f, h))
        }
        "QA" -> {
            drawRect(FLAG_MAROON)
            val p = Path().apply {
                moveTo(0f, 0f)
                lineTo(w * 0.30f, 0f)
                val steps = 8
                val stepH = h / steps
                for (i in 0 until steps) {
                    lineTo(w * 0.42f, (i + 0.5f) * stepH)
                    lineTo(w * 0.30f, (i + 1f) * stepH)
                }
                lineTo(0f, h)
                close()
            }
            drawPath(p, FLAG_WHITE)
        }
        "BH" -> {
            drawRect(Color(0xFFCE1126))
            val p = Path().apply {
                moveTo(0f, 0f)
                lineTo(w * 0.30f, 0f)
                val steps = 5
                val stepH = h / steps
                for (i in 0 until steps) {
                    lineTo(w * 0.46f, (i + 0.5f) * stepH)
                    lineTo(w * 0.30f, (i + 1f) * stepH)
                }
                lineTo(0f, h)
                close()
            }
            drawPath(p, FLAG_WHITE)
        }
        "SA" -> {
            drawRect(Color(0xFF006C35))
            drawRect(FLAG_WHITE, Offset(w * 0.26f, h * 0.58f), Size(w * 0.48f, h * 0.07f))
            drawRect(FLAG_WHITE, Offset(w * 0.28f, h * 0.38f), Size(w * 0.44f, h * 0.11f))
        }
        "PK" -> {
            drawRect(Color(0xFF01411C))
            drawRect(FLAG_WHITE, Offset.Zero, Size(w * 0.28f, h))
            drawCircle(FLAG_WHITE, radius = h * 0.21f, center = Offset(w * 0.60f, h * 0.50f))
            drawCircle(Color(0xFF01411C), radius = h * 0.17f, center = Offset(w * 0.65f, h * 0.46f))
            drawStar(w * 0.68f, h * 0.40f, h * 0.07f, FLAG_WHITE)
        }
        "IN" -> {
            hStripes(FLAG_SAFFRON, FLAG_WHITE, Color(0xFF138808))
            drawCircle(Color(0xFF000080), radius = h * 0.12f, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = h * 0.03f))
        }
        "IL" -> {
            drawRect(FLAG_WHITE)
            drawRect(Color(0xFF0038B8), Offset(0f, h * 0.15f), Size(w, h * 0.12f))
            drawRect(Color(0xFF0038B8), Offset(0f, h * 0.73f), Size(w, h * 0.12f))
            val r = h * 0.16f
            val cx = w * 0.5f
            val cy = h * 0.5f
            val t1 = Path().apply {
                moveTo(cx, cy - r)
                lineTo(cx + r * 0.87f, cy + r * 0.5f)
                lineTo(cx - r * 0.87f, cy + r * 0.5f)
                close()
            }
            val t2 = Path().apply {
                moveTo(cx, cy + r)
                lineTo(cx + r * 0.87f, cy - r * 0.5f)
                lineTo(cx - r * 0.87f, cy - r * 0.5f)
                close()
            }
            drawPath(t1, Color(0xFF0038B8), style = Stroke(width = h * 0.035f))
            drawPath(t2, Color(0xFF0038B8), style = Stroke(width = h * 0.035f))
        }
        "GR" -> {
            val sh = h / 9f
            for (i in 0 until 9) {
                drawRect(if (i % 2 == 0) Color(0xFF0D5EAF) else FLAG_WHITE, Offset(0f, i * sh), Size(w, sh + 1f))
            }
            val cw = w * 0.45f
            val ch = sh * 5f
            drawRect(Color(0xFF0D5EAF), Offset.Zero, Size(cw, ch))
            drawRect(FLAG_WHITE, Offset(0f, ch * 0.40f), Size(cw, ch * 0.20f))
            drawRect(FLAG_WHITE, Offset(cw * 0.40f, 0f), Size(cw * 0.20f, ch))
        }
        "PT" -> {
            drawRect(Color(0xFFFF0000))
            drawRect(Color(0xFF006600), Offset.Zero, Size(w * 0.40f, h))
            drawCircle(FLAG_YELLOW, radius = h * 0.16f, center = Offset(w * 0.40f, h * 0.50f))
            drawCircle(Color(0xFFFF0000), radius = h * 0.10f, center = Offset(w * 0.40f, h * 0.50f))
        }
        "MX" -> {
            vStripes(FLAG_GREEN_DARK, FLAG_WHITE, Color(0xFFCE1126))
            drawCircle(Color(0xFF7A4B2A), radius = w * 0.09f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "BR" -> {
            drawRect(Color(0xFF009B3A))
            val diamond = Path().apply {
                moveTo(w * 0.5f, h * 0.14f)
                lineTo(w * 0.88f, h * 0.5f)
                lineTo(w * 0.5f, h * 0.86f)
                lineTo(w * 0.12f, h * 0.5f)
                close()
            }
            drawPath(diamond, Color(0xFFFEDF00))
            drawCircle(Color(0xFF002776), radius = h * 0.21f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "CL" -> {
            hStripes(FLAG_WHITE, Color(0xFFD52B1E))
            drawRect(Color(0xFF0039A6), Offset.Zero, Size(w * 0.45f, h * 0.5f))
            drawStar(w * 0.24f, h * 0.27f, h * 0.11f, FLAG_WHITE)
        }
        "TH" -> hStripes(Color(0xFFA51931), FLAG_WHITE, Color(0xFF2D2A4A), Color(0xFF2D2A4A), FLAG_WHITE, Color(0xFFA51931))
        "VN" -> {
            drawRect(Color(0xFFDA251D))
            drawStar(w * 0.5f, h * 0.5f, h * 0.24f, Color(0xFFFFFF00))
        }
        "CN" -> {
            drawRect(Color(0xFFDE2910))
            drawStar(w * 0.30f, h * 0.34f, h * 0.15f, Color(0xFFFFDE00))
            drawCircle(Color(0xFFFFDE00), radius = h * 0.04f, center = Offset(w * 0.48f, h * 0.24f))
            drawCircle(Color(0xFFFFDE00), radius = h * 0.04f, center = Offset(w * 0.53f, h * 0.34f))
            drawCircle(Color(0xFFFFDE00), radius = h * 0.04f, center = Offset(w * 0.49f, h * 0.45f))
        }
        "HK" -> {
            drawRect(Color(0xFFDE2910))
            for (i in 0 until 5) {
                val a = (-90.0 + i * 72.0) * (PI / 180.0)
                drawCircle(FLAG_WHITE, radius = h * 0.10f, center = Offset(w * 0.5f + (cos(a) * h * 0.16f).toFloat(), h * 0.5f + (sin(a) * h * 0.16f).toFloat()))
            }
        }
        "TW" -> {
            drawRect(Color(0xFFFE0000))
            drawRect(Color(0xFF000095), Offset.Zero, Size(w * 0.50f, h * 0.52f))
            drawStar(w * 0.27f, h * 0.28f, h * 0.13f, FLAG_WHITE)
        }
        "MY" -> {
            val sh = h / 14f
            for (i in 0 until 14) {
                drawRect(if (i % 2 == 0) Color(0xFFCC0001) else FLAG_WHITE, Offset(0f, i * sh), Size(w, sh + 1f))
            }
            drawRect(Color(0xFF010066), Offset.Zero, Size(w * 0.50f, h * 0.57f))
            drawCircle(Color(0xFFFFCC00), radius = h * 0.14f, center = Offset(w * 0.25f, h * 0.28f))
            drawCircle(Color(0xFF010066), radius = h * 0.11f, center = Offset(w * 0.29f, h * 0.28f))
        }
        "PH" -> {
            hStripes(Color(0xFF0038A8), Color(0xFFCE1126))
            leftTriangle(FLAG_WHITE, 0.48f)
            drawCircle(Color(0xFFFCD116), radius = h * 0.10f, center = Offset(w * 0.19f, h * 0.5f))
        }
        "AU" -> {
            drawRect(FLAG_BLUE_DARK)
            drawUnionJackCorner(w, h)
            drawStar(w * 0.75f, h * 0.30f, h * 0.065f, FLAG_WHITE)
            drawStar(w * 0.70f, h * 0.60f, h * 0.065f, FLAG_WHITE)
            drawStar(w * 0.82f, h * 0.50f, h * 0.055f, FLAG_WHITE)
            drawStar(w * 0.28f, h * 0.74f, h * 0.095f, FLAG_WHITE)
        }
        "NZ" -> {
            drawRect(FLAG_BLUE_DARK)
            drawUnionJackCorner(w, h)
            drawStar(w * 0.74f, h * 0.28f, h * 0.06f, Color(0xFFCC142B))
            drawStar(w * 0.80f, h * 0.52f, h * 0.06f, Color(0xFFCC142B))
            drawStar(w * 0.72f, h * 0.74f, h * 0.07f, Color(0xFFCC142B))
        }
        "KZ" -> {
            drawRect(Color(0xFF00AFCA))
            drawCircle(Color(0xFFFEC50C), radius = h * 0.19f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "ZA" -> {
            hStripes(Color(0xFFE03C31), Color(0xFF001489))
            drawRect(FLAG_WHITE, Offset(0f, h * 0.34f), Size(w, h * 0.32f))
            drawRect(Color(0xFF007749), Offset(0f, h * 0.38f), Size(w, h * 0.24f))
            leftTriangle(FLAG_WHITE, 0.52f)
            leftTriangle(Color(0xFF007749), 0.44f)
            leftTriangle(Color(0xFFFFB81C), 0.31f)
            leftTriangle(FLAG_BLACK, 0.24f)
        }
    }
}
