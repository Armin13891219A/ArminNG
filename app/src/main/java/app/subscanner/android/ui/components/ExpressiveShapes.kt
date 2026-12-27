package app.subscanner.android.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalSubColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Pure-math Google Material 3 Expressive rounded-polygon silhouettes (Cookie / Clover / SoftBurst / Scallop).
 * Samples polar harmonic curves smoothly and joins via midpoint quadratic Beziers for zero sharp artifacts.
 */
private data class ExpressiveProfile(val lobes: Float, val depth: Float, val squareness: Float = 0f)

private val ExpressiveProfiles = arrayOf(
    ExpressiveProfile(lobes = 9f, depth = 0.13f),                    // 9-sided soft cookie
    ExpressiveProfile(lobes = 4f, depth = 0.18f, squareness = 0.10f), // Rounded clover / squircle
    ExpressiveProfile(lobes = 12f, depth = 0.16f),                   // Soft sunny burst
    ExpressiveProfile(lobes = 6f, depth = 0.21f),                    // 6-petal flower / scallop
)

private fun evalProfileRadius(profile: ExpressiveProfile, theta: Float): Float {
    val harmonic = 1f - profile.depth * (0.5f - 0.5f * cos(profile.lobes * theta))
    if (profile.squareness <= 0f) return harmonic
    // Softly blend a superellipse feel for the 4-sided squircle/clover phase
    val sq = 1f + profile.squareness * cos(4f * theta) * 0.35f
    return harmonic * sq
}

private fun smoothStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/**
 * Builds a closed smooth rounded-polygon [Path] morphing continuously across [ExpressiveProfiles]
 * as [morphPhase] runs from `0f` to `ExpressiveProfiles.size.toFloat()`.
 */
fun buildExpressivePolygonPath(
    cx: Float,
    cy: Float,
    radius: Float,
    morphPhase: Float,
    rotationRad: Float = 0f,
    samples: Int = 96,
): Path {
    val count = ExpressiveProfiles.size
    val wrapped = ((morphPhase % count) + count) % count
    val idxA = floor(wrapped).toInt().coerceIn(0, count - 1)
    val idxB = (idxA + 1) % count
    val blend = smoothStep(wrapped - idxA)
    val profA = ExpressiveProfiles[idxA]
    val profB = ExpressiveProfiles[idxB]

    val xs = FloatArray(samples)
    val ys = FloatArray(samples)
    val maxScale = 1.0f
    for (i in 0 until samples) {
        val theta = (i.toFloat() / samples) * (2f * PI.toFloat())
        val rNorm = evalProfileRadius(profA, theta) * (1f - blend) + evalProfileRadius(profB, theta) * blend
        val r = radius * rNorm.coerceAtMost(maxScale)
        val ang = theta + rotationRad
        xs[i] = cx + r * cos(ang)
        ys[i] = cy + r * sin(ang)
    }

    return Path().apply {
        val startX = (xs[samples - 1] + xs[0]) * 0.5f
        val startY = (ys[samples - 1] + ys[0]) * 0.5f
        moveTo(startX, startY)
        for (i in 0 until samples) {
            val next = (i + 1) % samples
            val midX = (xs[i] + xs[next]) * 0.5f
            val midY = (ys[i] + ys[next]) * 0.5f
            quadraticTo(xs[i], ys[i], midX, midY)
        }
        close()
    }
}

/** Static single-profile rounded cookie/scallop [Path] for icons and badges. */
fun buildCookiePath(
    cx: Float,
    cy: Float,
    radius: Float,
    lobes: Int = 8,
    depth: Float = 0.14f,
    rotationRad: Float = 0f,
    samples: Int = 72,
): Path {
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
            quadraticTo(xs[i], ys[i], (xs[i] + xs[next]) * 0.5f, (ys[i] + ys[next]) * 0.5f)
        }
        close()
    }
}

/** Reusable Compose [Shape] for a static Material 3 Expressive rounded cookie/scallop container. */
class ExpressiveCookieShape(
    private val lobes: Int = 8,
    private val depth: Float = 0.12f,
    private val rotationDeg: Float = 0f,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = minOf(size.width, size.height) * 0.5f
        val path = buildCookiePath(
            cx = size.width * 0.5f,
            cy = size.height * 0.5f,
            radius = r,
            lobes = lobes,
            depth = depth,
            rotationRad = rotationDeg * (PI.toFloat() / 180f),
        )
        return Outline.Generic(path)
    }
}

/**
 * Animated Google Material 3 Expressive morphing rounded-polygon badge / loader.
 * Smoothly cycles through Cookie -> Clover -> SoftBurst -> Scallop silhouettes with gentle rotation.
 * Zero blur, zero gradients, respects reduced motion.
 */
@Composable
fun MorphingExpressiveBadge(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    fillColor: Color = LocalSubColors.current.accent,
    strokeColor: Color = Color.Transparent,
    animate: Boolean = true,
    cycleDurationMs: Int = 4800,
    content: @Composable (() -> Unit)? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    val runAnim = animate && !reducedMotion

    val morphPhase: Float
    val rotationDeg: Float
    if (runAnim) {
        val inf = rememberInfiniteTransition(label = "expressiveMorph")
        morphPhase = inf.animateFloat(
            initialValue = 0f,
            targetValue = ExpressiveProfiles.size.toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = cycleDurationMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "morphPhase",
        ).value
        rotationDeg = inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = cycleDurationMs * 3, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "morphRot",
        ).value
    } else {
        morphPhase = 0f
        rotationDeg = 0f
    }

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val r = minOf(this.size.width, this.size.height) * 0.48f
            val path = buildExpressivePolygonPath(
                cx = this.size.width * 0.5f,
                cy = this.size.height * 0.5f,
                radius = r,
                morphPhase = morphPhase,
                rotationRad = rotationDeg * (PI.toFloat() / 180f),
                samples = 84,
            )
            if (fillColor != Color.Transparent) {
                drawPath(path = path, color = fillColor)
            }
            if (strokeColor != Color.Transparent) {
                drawPath(
                    path = path,
                    color = strokeColor,
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
        content?.invoke()
    }
}

/**
 * Authentic Google Material 3 Expressive Wavy Linear Progress Indicator (determinate).
 * - Active portion (`0 .. progress`): smooth traveling sinusoidal wave with rounded caps.
 * - Clean gap between wave head and flat inactive track line.
 * - Trailing circular stop-indicator dot on the track end.
 * Zero blur, zero gradients, respects reduced motion and RTL/LTR (always fills left-to-right).
 */
@Composable
fun WavyLinearProgressIndicator(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = LocalSubColors.current.accent,
    trackColor: Color = LocalSubColors.current.hairline,
    strokeWidth: Dp = 4.dp,
    wavelength: Dp = 28.dp,
    amplitude: Dp = 3.2.dp,
    animated: Boolean = true,
) {
    val reducedMotion = LocalReducedMotion.current
    val clampedTarget = progress.coerceIn(0f, 1f)
    val smoothProgress by animateFloatAsState(
        targetValue = clampedTarget,
        animationSpec = if (reducedMotion) spring(stiffness = Spring.StiffnessHigh) else spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "wavyProgress",
    )

    val phase = if (animated && !reducedMotion && smoothProgress in 0.01f..0.999f) {
        val inf = rememberInfiniteTransition(label = "wavyPhase")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1250, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wavyOffset",
        ).value
    } else 0f

    val totalHeight = (amplitude * 2f) + strokeWidth + 2.dp
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(totalHeight),
    ) {
        val w = size.width
        val cy = size.height * 0.5f
        val sw = strokeWidth.toPx()
        val padX = sw * 0.5f
        val usableW = (w - sw).coerceAtLeast(1f)
        val activeX = padX + smoothProgress * usableW
        val gapPx = 5.5.dp.toPx()
        val wlPx = wavelength.toPx().coerceAtLeast(12f)
        // Gently flatten wave amplitude when very close to 0% or 100% (authentic M3 Expressive behavior)
        val ampScale = when {
            !animated || reducedMotion -> 0f
            smoothProgress < 0.06f -> smoothProgress / 0.06f
            smoothProgress > 0.94f -> (1f - smoothProgress) / 0.06f
            else -> 1f
        }.coerceIn(0f, 1f)
        val ampPx = amplitude.toPx() * ampScale

        // 1. Flat remaining track + trailing stop dot
        val trackStartX = if (smoothProgress > 0.005f) activeX + gapPx else padX
        val trackEndX = w - padX
        if (trackStartX < trackEndX) {
            drawLine(
                color = trackColor,
                start = Offset(trackStartX, cy),
                end = Offset(trackEndX, cy),
                strokeWidth = sw,
                cap = StrokeCap.Round,
            )
            if (smoothProgress < 0.985f) {
                drawCircle(
                    color = color,
                    radius = sw * 0.45f,
                    center = Offset(trackEndX, cy),
                )
            }
        }

        // 2. Sinusoidal active wave segment
        if (smoothProgress > 0.005f) {
            val endX = activeX.coerceAtLeast(padX + 1f)
            val stepPx = 2.5f
            val path = Path()
            var x = padX
            var first = true
            while (x <= endX) {
                val y = cy + ampPx * sin((x / wlPx) * (2f * PI.toFloat()) - phase)
                if (first) {
                    path.moveTo(x, y)
                    first = false
                } else {
                    path.lineTo(x, y)
                }
                if (x == endX) break
                x = (x + stepPx).coerceAtMost(endX)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

/**
 * Authentic Google Material 3 Expressive Wavy Indeterminate Progress Indicator.
 * Draws a traveling sinusoidal segment sweeping smoothly across the flat track.
 */
@Composable
fun WavyIndeterminateProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = LocalSubColors.current.accent,
    trackColor: Color = LocalSubColors.current.hairline,
    strokeWidth: Dp = 3.8.dp,
    wavelength: Dp = 26.dp,
    amplitude: Dp = 2.8.dp,
) {
    val reducedMotion = LocalReducedMotion.current
    val sweep: Float
    val phase: Float
    if (!reducedMotion) {
        val inf = rememberInfiniteTransition(label = "wavyIndet")
        sweep = inf.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.05f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1650, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wavySweep",
        ).value
        phase = inf.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1050, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wavyIndetPhase",
        ).value
    } else {
        sweep = 0.25f
        phase = 0f
    }

    val totalHeight = (amplitude * 2f) + strokeWidth + 2.dp
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(totalHeight),
    ) {
        val w = size.width
        val cy = size.height * 0.5f
        val sw = strokeWidth.toPx()
        val padX = sw * 0.5f
        val usableW = (w - sw).coerceAtLeast(1f)
        val segFrac = 0.36f + 0.14f * (1f - abs(sweep - 0.35f).coerceIn(0f, 0.7f) / 0.7f)
        val startX = (padX + sweep * usableW).coerceIn(padX, w - padX)
        val endX = (padX + (sweep + segFrac) * usableW).coerceIn(padX, w - padX)
        val wlPx = wavelength.toPx().coerceAtLeast(12f)
        val ampPx = if (reducedMotion) 0f else amplitude.toPx()

        // Base track
        drawLine(
            color = trackColor,
            start = Offset(padX, cy),
            end = Offset(w - padX, cy),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )

        if (endX - startX > 2f) {
            val path = Path()
            var x = startX
            var first = true
            while (x <= endX) {
                val y = cy + ampPx * sin((x / wlPx) * (2f * PI.toFloat()) - phase)
                if (first) {
                    path.moveTo(x, y)
                    first = false
                } else {
                    path.lineTo(x, y)
                }
                if (x == endX) break
                x = (x + 2.5f).coerceAtMost(endX)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}
