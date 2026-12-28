package app.subscanner.android.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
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
 * Morph blend with a non-zero derivative at both ends (0.65), so the shape
 * never dwells on a silhouette and then lurches into the next one the way a
 * plain smoothStep (derivative 0 at every integer phase) does. The derivative
 * matches across segment boundaries, so velocity is continuous through the loop.
 */
private fun morphBlend(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x - 0.35f * sin(2f * PI.toFloat() * x) / (2f * PI.toFloat())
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
    val blend = morphBlend(wrapped - idxA)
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

    // Phase-accumulating clock: changing cycleDurationMs (idle/busy/connected)
    // only changes the speed, never the phase, so the silhouette cannot jump
    // back to phase 0 the way a restarted infiniteRepeatable tween did.
    var morphPhase by remember { mutableFloatStateOf(0f) }
    var rotationDeg by remember { mutableFloatStateOf(0f) }
    val speedFactor by animateFloatAsState(
        targetValue = if (runAnim) 1f else 0f,
        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
        label = "morphSpeed",
    )
    val cycleMs = cycleDurationMs.coerceAtLeast(600).toFloat()
    LaunchedEffect(runAnim, cycleMs) {
        var lastMs = -1L
        while (true) {
            val frameMs = withFrameMillis { it }
            if (lastMs >= 0L) {
                val dtMs = (frameMs - lastMs).coerceIn(0L, 50L).toFloat()
                if (speedFactor > 0.001f) {
                    morphPhase = (morphPhase + dtMs * speedFactor * 4f / cycleMs) % 4f
                    rotationDeg = (rotationDeg + dtMs * speedFactor * 360f / (cycleMs * 3f)) % 360f
                } else if (!runAnim) {
                    // Settle onto the nearest silhouette instead of snapping to 0.
                    val targetPhase = kotlin.math.round(morphPhase)
                    val targetRot = kotlin.math.round(rotationDeg / 360f) * 360f
                    val k = 1f - kotlin.math.exp(-dtMs / 140f)
                    morphPhase += (targetPhase - morphPhase) * k
                    rotationDeg += (targetRot - rotationDeg) * k
                    if (abs(targetPhase - morphPhase) < 0.001f && abs(targetRot - rotationDeg) < 0.05f) {
                        morphPhase = targetPhase % 4f
                        rotationDeg = targetRot % 360f
                        break
                    }
                }
            }
            lastMs = frameMs
        }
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
                samples = 64,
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
    animateProgress: Boolean = true,
) {
    val reducedMotion = LocalReducedMotion.current
    val clampedTarget = progress.coerceIn(0f, 1f)
    val smoothProgress by animateFloatAsState(
        targetValue = clampedTarget,
        animationSpec = when {
            reducedMotion || !animateProgress -> snap()
            else -> spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 320f)
        },
        label = "wavyProgress",
    )

    // The phase transition is ALWAYS composed. Previously it only existed
    // while 0.01 < progress < 0.999, so crossing either threshold destroyed
    // it and the wave pattern jumped by up to a full wavelength. Only the
    // amplitude fades in/out now; the phase itself never resets.
    val inf = rememberInfiniteTransition(label = "wavyPhase")
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavyOffset",
    )
    val ampFactor by animateFloatAsState(
        targetValue = if (animated && !reducedMotion) 1f else 0f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "wavyAmpFactor",
    )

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
        val edgeScale = when {
            smoothProgress < 0.06f -> smoothStep(smoothProgress / 0.06f)
            smoothProgress > 0.94f -> smoothStep((1f - smoothProgress) / 0.06f)
            else -> 1f
        }.coerceIn(0f, 1f)
        val ampScale = ampFactor * edgeScale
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
            val stopAlpha = ((0.995f - smoothProgress) / 0.03f).coerceIn(0f, 1f)
            if (stopAlpha > 0.01f) {
                drawCircle(
                    color = color.copy(alpha = color.alpha * stopAlpha),
                    radius = sw * 0.45f,
                    center = Offset(trackEndX, cy),
                )
            }
        }

        // 2. Sinusoidal active wave segment
        if (smoothProgress > 0.005f) {
            val endX = activeX.coerceAtLeast(padX + 1f)
            val stepPx = (wlPx / 14f).coerceIn(1.5f, 4f)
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
                color = color.copy(alpha = color.alpha * ampFactor),
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        if (ampFactor < 0.99f) {
            // Reduced-motion resting segment, cross-faded with the moving one.
            drawLine(
                color = color.copy(alpha = color.alpha * (1f - ampFactor)),
                start = Offset(padX + usableW * 0.28f, cy),
                end = Offset(padX + usableW * 0.68f, cy),
                strokeWidth = sw,
                cap = StrokeCap.Round,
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
    // Seamless loop: the segment starts fully off-track left and ends fully
    // off-track right at constant speed, and the wave phase runs exactly two
    // cycles per sweep, so the restart frame is identical to the first frame.
    // (Before: FastOutSlowIn sweep -0.35..1.05 left the track empty and dead
    // for the last third of every cycle, then re-entered fast, with a wave
    // phase that differed every loop — the classic bad-cut GIF loop.)
    val inf = rememberInfiniteTransition(label = "wavyIndet")
    val sweep by inf.animateFloat(
        initialValue = -0.42f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavySweep",
    )
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavyIndetPhase",
    )
    val motionAlpha by animateFloatAsState(
        targetValue = if (reducedMotion) 0f else 1f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "wavyIndetMotionAlpha",
    )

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
        val sweepT = ((sweep + 0.42f) / 1.42f).coerceIn(0f, 1f)
        val segFrac = 0.34f + 0.12f * sin(PI.toFloat() * sweepT)
        val startX = (padX + sweep * usableW).coerceIn(padX, w - padX)
        val endX = (padX + (sweep + segFrac) * usableW).coerceIn(padX, w - padX)
        val wlPx = wavelength.toPx().coerceAtLeast(12f)
        val ampPx = amplitude.toPx() * motionAlpha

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
                x = (x + (wlPx / 14f).coerceIn(1.5f, 4f)).coerceAtMost(endX)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}
