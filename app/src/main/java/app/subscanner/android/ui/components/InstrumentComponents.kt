package app.subscanner.android.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import app.subscanner.android.core.CountryGroup
import app.subscanner.android.core.ScanStage
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Returns a clean 2-letter uppercase ISO 3166-1 alpha-2 code (zero emoji). */
fun countryFlagEmoji(code: String): String {
    val clean = code.trim().uppercase(Locale.US)
    return if (clean.length == 2 && clean.all { it in 'A'..'Z' }) clean else "GL"
}

/** Crisp vector country flag badge (zero emoji, ISO monogram fallback for unknown codes). */
@Composable
fun CountryCodeBadge(
    code: String,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    highlighted: Boolean = false,
    backgroundColor: Color = LocalSubColors.current.surfaceElevated,
) {
    VectorCountryFlag(
        code = code,
        modifier = modifier,
        size = size,
        highlighted = highlighted,
        fallbackBg = backgroundColor,
    )
}

/**
 * Machined anodized card with crisp solid hairline rim (zero blur, zero gradients).
 */
@Composable
fun MachinedCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    backgroundColor: Color = LocalSubColors.current.surface,
    borderColor: Color = Color.Transparent,
    borderWidth: Dp = 0.dp,
    useLiveBackdrop: Boolean = false,
    refractDp: Dp = 8.dp,
    bezelDp: Dp = 16.dp,
    dispersion: Float = 0.07f,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Surface(
        modifier = modifier.clip(shape),
        shape = shape,
        color = backgroundColor,
        border = if (borderWidth > 0.dp && borderColor != Color.Transparent) {
            BorderStroke(borderWidth, borderColor)
        } else null,
    ) {
        Box(content = content)
    }
}

/** Crisp brand lockup mark mirroring the launcher reticle icon. */
@Composable
fun BrandReticleBadge(modifier: Modifier = Modifier) {
    val c = LocalSubColors.current
    Box(
        modifier = modifier
            .size(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.surfaceElevated)
            .border(
                width = 1.dp,
                color = c.hairline,
                shape = RoundedCornerShape(12.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(22.dp)) {
            val w = size.width
            val center = Offset(w / 2f, w / 2f)
            drawCircle(
                color = c.inkPrimary,
                radius = w * 0.30f,
                center = center,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.7.dp.toPx()),
            )
            drawCircle(color = c.inkPrimary, radius = w * 0.09f, center = center)
            drawLine(c.signalAmber, Offset(w / 2f, w * 0.04f), Offset(w / 2f, w * 0.22f), 1.9.dp.toPx(), StrokeCap.Round)
            drawLine(c.signalAmber, Offset(w / 2f, w * 0.78f), Offset(w / 2f, w * 0.96f), 1.9.dp.toPx(), StrokeCap.Round)
            drawLine(c.signalAmber, Offset(w * 0.04f, w / 2f), Offset(w * 0.22f, w / 2f), 1.9.dp.toPx(), StrokeCap.Round)
            drawLine(c.signalAmber, Offset(w * 0.78f, w / 2f), Offset(w * 0.96f, w / 2f), 1.9.dp.toPx(), StrokeCap.Round)
        }
    }
}

/** 4-bar miniature ping quality indicator. */
@Composable
fun SignalBars(pingMs: Int, modifier: Modifier = Modifier) {
    val c = LocalSubColors.current
    val level = when {
        pingMs <= 0 -> 0
        pingMs < 160 -> 4
        pingMs < 260 -> 3
        pingMs < 420 -> 2
        else -> 1
    }
    val activeColor by animateColorAsState(
        targetValue = when (level) {
            4, 3 -> c.statusGreen
            2 -> c.signalAmber
            1 -> c.statusRed
            else -> c.inkMuted
        },
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "signalBarsColor",
    )
    Canvas(modifier = modifier.size(width = 16.dp, height = 12.dp)) {
        val barW = 2.6.dp.toPx()
        val gap = 1.6.dp.toPx()
        for (i in 0 until 4) {
            val hFrac = 0.35f + i * 0.21f
            val bh = size.height * hFrac
            val x = i * (barW + gap)
            drawRoundRect(
                color = if (i < level) activeColor else c.hairline,
                topLeft = Offset(x, size.height - bh),
                size = Size(barW, bh),
                cornerRadius = CornerRadius(1.2.dp.toPx(), 1.2.dp.toPx()),
            )
        }
    }
}

/**
 * Upgraded aerospace horizon telemetry gauge (Linear Plan 3557941466).
 * Features a subtle radial zenith glow, curved perspective tick arc, luminous sweep trail,
 * and pulsing active stage indicator respecting reduced motion.
 */
@Composable
fun TelemetryHorizonGauge(
    progress: Float,
    stage: ScanStage,
    isRunning: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current

    val clamped = progress.coerceIn(0f, 1f)
    // Single spring for the whole gauge. The wavy bar below is fed this value
    // with animateProgress=false; previously it springed a second time, so the
    // percentage/ticks ran ahead of the wave head with ~450ms of rubber lag.
    val animatedProgress by animateFloatAsState(
        targetValue = clamped,
        animationSpec = if (reducedMotion) snap() else spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 320f,
        ),
        label = "horizonProgress",
    )
    val pct = (animatedProgress * 100f).roundToInt()

    val accentColor by animateColorAsState(
        targetValue = when {
            stage == ScanStage.DONE -> c.statusGreen
            stage == ScanStage.ERROR -> c.statusRed
            isRunning -> c.signalAmber
            else -> c.primaryPill
        },
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "gaugeAccent",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    // Fixed 14dp slot: swapping a 14dp badge for a 7dp dot used
                    // to shift the stage label sideways in one frame.
                    Box(modifier = Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                        if (isRunning) {
                            MorphingExpressiveBadge(
                                size = 14.dp,
                                fillColor = c.accent,
                                cycleDurationMs = 3400,
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(accentColor.copy(alpha = 0.9f)),
                            )
                        }
                    }
                    Text(
                        text = s.stageLabel(stage),
                        fontFamily = VazirmatnFontFamily,
                        color = if (isRunning || stage == ScanStage.DONE || stage == ScanStage.ERROR) accentColor else c.inkSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(2.dp))
                androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = "$pct",
                            style = TextStyle(
                                color = c.inkPrimary,
                                fontSize = 46.sp,
                                lineHeight = 50.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = (-1.6).sp,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                        Text(
                            text = "%",
                            modifier = Modifier.padding(start = 3.dp, bottom = 9.dp),
                            style = TextStyle(
                                color = c.inkMuted,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Medium,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                    }
                }
            }

            // Stage milestones always follow left-to-right gauge direction
            androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    StageChip(
                        "FETCH",
                        active = stage == ScanStage.FETCH,
                        done = stage == ScanStage.TCP || stage == ScanStage.XRAY || stage == ScanStage.DONE,
                    )
                    StageChip(
                        "TCP",
                        active = stage == ScanStage.TCP,
                        done = stage == ScanStage.XRAY || stage == ScanStage.DONE,
                    )
                    StageChip(
                        "XRAY",
                        active = stage == ScanStage.XRAY,
                        done = stage == ScanStage.DONE,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Google Material 3 Expressive wavy progress indicator (always fills left-to-right)
        androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            WavyLinearProgressIndicator(
                progress = animatedProgress,
                color = if (stage == ScanStage.DONE) c.statusGreen else if (stage == ScanStage.ERROR) c.statusRed else c.accent,
                trackColor = c.surfaceElevated,
                strokeWidth = 4.2.dp,
                wavelength = 28.dp,
                amplitude = 3.4.dp,
                animated = isRunning,
                animateProgress = false,
                modifier = Modifier.semantics { contentDescription = "${s.stageLabel(stage)} $pct%" },
            )
        }

        Spacer(Modifier.height(10.dp))

        // Curved horizon tick compass
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            val w = size.width
            val h = size.height
            val reticleX = animatedProgress.coerceIn(0.02f, 0.98f) * w
            val rt = (animatedProgress - 0.5f) * 2f
            val reticleBaseY = h * 0.42f + (rt * rt) * (h * 0.30f)

            // Crisp solid hairline horizon arc (zero gradients)
            val arcPath = Path().apply {
                moveTo(0f, h * 0.78f)
                quadraticTo(w / 2f, h * 0.24f, w, h * 0.78f)
            }
            drawPath(
                path = arcPath,
                color = c.hairline,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()),
            )

            val tickCount = 52
            val activePos = animatedProgress * (tickCount - 1)
            for (i in 0 until tickCount) {
                val frac = i.toFloat() / (tickCount - 1)
                val x = frac * w
                val t = (frac - 0.5f) * 2f
                val curveY = h * 0.42f + (t * t) * (h * 0.30f)
                val edgeFade = (1f - abs(t) * 0.76f).coerceIn(0.14f, 1f)
                val isMajor = i % 6 == 0
                val isMid = i % 3 == 0 && !isMajor
                val tickH = when {
                    isMajor -> 16.dp.toPx()
                    isMid -> 11.dp.toPx()
                    else -> 6.5.dp.toPx()
                }
                // Continuous per-tick blend instead of 52 discrete color steps.
                val lit = (activePos - i + 1f).coerceIn(0f, 1f)
                val litColor = when {
                    isRunning -> c.accent
                    stage == ScanStage.DONE -> c.statusGreen
                    else -> c.primaryPill
                }
                val tickColor = androidx.compose.ui.graphics.lerp(
                    c.inkMuted.copy(alpha = edgeFade * 0.42f),
                    litColor.copy(alpha = edgeFade),
                    lit,
                )
                val sw = if (isMajor) 1.8.dp.toPx() else 1.1.dp.toPx()
                drawLine(
                    color = tickColor,
                    start = Offset(x, curveY - tickH * 0.38f),
                    end = Offset(x, curveY + tickH * 0.62f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }

            // Active reticle needle & triangle caret
            val needleColor = if (isRunning) c.accent else c.inkPrimary
            drawLine(
                color = needleColor,
                start = Offset(reticleX, (reticleBaseY - 19.dp.toPx()).coerceAtLeast(3f)),
                end = Offset(reticleX, (reticleBaseY + 16.dp.toPx()).coerceAtMost(h - 3f)),
                strokeWidth = 2.2.dp.toPx(),
                cap = StrokeCap.Round,
            )
            val tipY = (reticleBaseY - 22.dp.toPx()).coerceAtLeast(0f)
            val tri = Path().apply {
                moveTo(reticleX - 4.5.dp.toPx(), tipY)
                lineTo(reticleX + 4.5.dp.toPx(), tipY)
                lineTo(reticleX, tipY + 5.5.dp.toPx())
                close()
            }
            drawPath(tri, needleColor)
        }
    }
}

@Composable
private fun StageChip(label: String, active: Boolean, done: Boolean) {
    val c = LocalSubColors.current
    val dot by animateColorAsState(
        targetValue = when {
            active -> c.accent
            done -> c.statusGreen
            else -> c.hairline
        },
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "stageChipDot",
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dot),
        )
        Text(
            text = label,
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = if (active || done) c.inkPrimary else c.inkMuted,
        )
    }
}

/** Compact latency distribution bar strip across verified countries. */
@Composable
fun LatencyDistributionStrip(
    countries: List<CountryGroup>,
    modifier: Modifier = Modifier,
) {
    val c = LocalSubColors.current
    if (countries.isEmpty()) return
    val bars = countries.sortedBy { it.bestPingMs }.take(12)
    val maxPing = (bars.maxOfOrNull { it.bestPingMs } ?: 400).coerceAtLeast(150)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(26.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        bars.forEach { g ->
            key(g.code) {
                val frac = (1f - (g.bestPingMs.toFloat() / (maxPing * 1.15f))).coerceIn(0.22f, 1f)
                val barHeight by animateDpAsState(
                    targetValue = (22f * frac).dp,
                    animationSpec = spring(dampingRatio = 0.9f, stiffness = 300f),
                    label = "latencyBarHeight",
                )
                val color by animateColorAsState(
                    targetValue = when {
                        g.bestPingMs < 160 -> c.statusGreen
                        g.bestPingMs < 280 -> c.signalAmber
                        else -> c.inkSecondary
                    },
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                    label = "latencyBarColor",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(barHeight)
                        .clip(RoundedCornerShape(3.dp))
                        .background(color.copy(alpha = 0.78f)),
                )
            }
        }
    }
}

/**
 * High-contrast pill primary CTA inspired by FocusFlight (1172592418) with machined spring press.
 */
@Composable
fun PrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = LocalSubColors.current.primaryPill,
    contentColor: Color = LocalSubColors.current.primaryPillInk,
    showDot: Boolean = false,
) {
    val reducedMotion = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 0.97f else 1f,
        animationSpec = if (pressed) {
            spring(dampingRatio = 0.85f, stiffness = 700f)
        } else {
            spring(dampingRatio = 0.68f, stiffness = 500f)
        },
        label = "ctaScale",
    )
    val animatedContainer by animateColorAsState(
        targetValue = containerColor,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "ctaContainer",
    )
    val animatedContent by animateColorAsState(
        targetValue = contentColor,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "ctaContent",
    )

    Surface(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .height(54.dp)
            .clip(RoundedCornerShape(27.dp))
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(27.dp),
        color = animatedContainer,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
    ) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 24.dp),
        ) {
            AnimatedVisibility(
                visible = showDot,
                enter = fadeIn(tween(160)) + scaleIn(spring(dampingRatio = 0.7f, stiffness = 500f), initialScale = 0.4f),
                exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.4f),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(animatedContent.copy(alpha = 0.85f)),
                    )
                    Spacer(Modifier.width(9.dp))
                }
            }
            Text(
                text = text,
                fontFamily = VazirmatnFontFamily,
                color = animatedContent,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/**
 * Aviation-style compact country/protocol chip inspired by FocusFlight BND/JSK tags (1172592418).
 */
@Composable
fun AviationChip(
    text: String,
    highlighted: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val c = LocalSubColors.current
    val chipBg by animateColorAsState(
        targetValue = if (highlighted) c.accent.copy(alpha = if (c.isDark) 0.16f else 0.12f) else c.chipMuted,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "aviationChipBg",
    )
    val chipBorder by animateColorAsState(
        targetValue = if (highlighted) c.accent.copy(alpha = 0.48f) else c.hairline,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "aviationChipBorder",
    )
    val chipText by animateColorAsState(
        targetValue = if (highlighted) c.accent else c.inkSecondary,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "aviationChipText",
    )
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(7.dp),
        color = chipBg,
        border = BorderStroke(1.dp, chipBorder),
    ) {
        Text(
            text = text.uppercase(),
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            color = chipText,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 0.5.sp,
        )
    }
}

/**
 * Tactile tick-mark ruler slider inspired by FocusFlight duration slider (open-ui 1172592418).
 */
@Composable
fun RulerSlider(
    label: String,
    value: Int,
    valueRange: IntRange,
    step: Int,
    formatValue: (Int) -> String,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalSubColors.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current
    // Gesture lambdas must never capture a stale value (pointerInput keys do
    // not include value, by design, so the detector is not restarted mid-drag).
    val currentValue by rememberUpdatedState(value)
    var widthPx by remember { mutableIntStateOf(1) }
    var lastHapticVal by remember { mutableIntStateOf(value) }
    var dragAccum by remember { mutableFloatStateOf(0f) }
    var dragging by remember { androidx.compose.runtime.mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(-1f) }

    val totalSteps = ((valueRange.last - valueRange.first) / step).coerceAtLeast(1)

    fun clampStep(raw: Int): Int {
        val snapped = valueRange.first + ((raw - valueRange.first).toFloat() / step).roundToInt() * step
        return snapped.coerceIn(valueRange.first, valueRange.last)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StepperButton("−") {
                    val next = clampStep(currentValue - step)
                    if (next != currentValue) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onValueChange(next)
                    }
                }
                Text(
                    text = formatValue(value),
                    style = TextStyle(
                        color = c.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily,
                        fontFeatureSettings = "tnum",
                    ),
                    modifier = Modifier.width(60.dp),
                    textAlign = TextAlign.Center,
                )
                StepperButton("+") {
                    val next = clampStep(currentValue + step)
                    if (next != currentValue) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onValueChange(next)
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        val snappedFracState = ((value - valueRange.first).toFloat() / (valueRange.last - valueRange.first)).coerceIn(0f, 1f)
        val animatedFrac by animateFloatAsState(
            targetValue = snappedFracState,
            animationSpec = if (reducedMotion) snap() else spring(dampingRatio = 0.88f, stiffness = 380f),
            label = "rulerFrac",
        )

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
                .pointerInput(valueRange, step, widthPx) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / widthPx.toFloat()).coerceIn(0f, 1f)
                        val target = clampStep(valueRange.first + (frac * (valueRange.last - valueRange.first)).roundToInt())
                        if (target != currentValue) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onValueChange(target)
                        }
                    }
                }
                .pointerInput(valueRange, step, widthPx) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            dragAccum = ((currentValue - valueRange.first).toFloat() / (valueRange.last - valueRange.first)) * widthPx
                            dragFrac = dragAccum / widthPx.toFloat()
                            lastHapticVal = currentValue
                        },
                        onDragEnd = { dragging = false; dragFrac = -1f },
                        onDragCancel = { dragging = false; dragFrac = -1f },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            dragAccum = (dragAccum + dragAmount).coerceIn(0f, widthPx.toFloat())
                            val frac = dragAccum / widthPx.toFloat()
                            dragFrac = frac
                            val next = clampStep(valueRange.first + (frac * (valueRange.last - valueRange.first)).roundToInt())
                            if (next != lastHapticVal) {
                                lastHapticVal = next
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onValueChange(next)
                            }
                        },
                    )
                },
        ) {
            val w = size.width
            val h = size.height
            val baseY = h * 0.72f
            val ticks = totalSteps.coerceAtMost(32)
            val snappedFrac = ((value - valueRange.first).toFloat() / (valueRange.last - valueRange.first)).coerceIn(0f, 1f)
            // Needle follows the finger continuously while dragging instead of
            // sticking to snapped steps; it settles on the step on release
            // through the animated fraction below.
            val valFrac = if (dragging && dragFrac >= 0f) dragFrac else animatedFrac

            for (i in 0..ticks) {
                val frac = i.toFloat() / ticks
                val x = frac * w
                val major = i % 4 == 0 || i == ticks
                val tickH = if (major) 15.dp.toPx() else 7.5.dp.toPx()
                val lit = ((valFrac - frac) * ticks + 1f).coerceIn(0f, 1f)
                val litColor = if (frac > valFrac * 0.72f) c.accent else c.inkPrimary.copy(alpha = 0.85f)
                drawLine(
                    color = androidx.compose.ui.graphics.lerp(c.inkMuted.copy(alpha = 0.36f), litColor, lit),
                    start = Offset(x, baseY - tickH),
                    end = Offset(x, baseY),
                    strokeWidth = if (major) 1.8.dp.toPx() else 1.1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            val px = valFrac * w
            drawLine(
                color = c.accent,
                start = Offset(px, 4.dp.toPx()),
                end = Offset(px, h - 1.dp.toPx()),
                strokeWidth = 2.4.dp.toPx(),
                cap = StrokeCap.Round,
            )
            val tri = Path().apply {
                moveTo(px - 4.dp.toPx(), 1.dp.toPx())
                lineTo(px + 4.dp.toPx(), 1.dp.toPx())
                lineTo(px, 6.dp.toPx())
                close()
            }
            drawPath(tri, c.accent)
        }
    }
}

@Composable
private fun StepperButton(symbol: String, onClick: () -> Unit) {
    val c = LocalSubColors.current
    val reducedMotion = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 650f),
        label = "stepperScale",
    )
    Surface(
        modifier = Modifier
            .size(30.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(9.dp))
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(9.dp),
        color = c.surfaceElevated,
        border = BorderStroke(1.dp, c.hairline),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text = symbol, color = c.inkPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
fun MinimalEmptyState(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalSubColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp, horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TrayEmptyGraphic(color = c.inkMuted, size = 68.dp)
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            fontFamily = VazirmatnFontFamily,
            color = c.inkPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            fontFamily = VazirmatnFontFamily,
            color = c.inkMuted,
            fontSize = 12.5.sp,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp,
        )
    }
}

enum class AppTab { HOME, CONFIGS, TELEGRAM, SETTINGS }

/**
 * Real Liquid Glass floating navigation dock inspired by Telegram's Liquid Glass tab bar:
 * - Zero blur: samples live scrolling content beneath the dock through our AGSL Snell refraction
 *   and RGB chromatic dispersion shader (`LiquidGlassSurface`, API 33+).
 * - Spring-animated sliding optical lens capsule travels smoothly between tabs in both RTL and LTR.
 */
@Composable
fun BottomNavBar(
    current: AppTab,
    onSelect: (AppTab) -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current
    val density = LocalDensity.current

    val items = listOf(
        AppTab.HOME to s.navHome,
        AppTab.CONFIGS to s.navConfigs,
        AppTab.TELEGRAM to s.navTelegram,
        AppTab.SETTINGS to s.navSettings,
    )

    val selectedIndex = items.indexOfFirst { it.first == current }.coerceAtLeast(0)
    val capsuleDir = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    var rowWidthPx by remember { mutableIntStateOf(0) }
    val capsuleAlpha by animateFloatAsState(
        targetValue = if (rowWidthPx > 0) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "navCapsuleAlpha",
    )
    val slotCount = items.size

    // Compose Modifier.offset automatically mirrors X in RTL, so selectedIndex aligns directly in both RTL and LTR.
    val animatedSlot by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = if (reducedMotion) snap() else spring(
            dampingRatio = 0.86f,
            stiffness = 450f,
        ),
        label = "liquidLensSlot",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp),
            shape = RoundedCornerShape(30.dp),
            color = c.dockSurface,
            border = BorderStroke(0.75.dp, c.hairline),
            shadowElevation = if (c.isDark) 0.dp else 4.dp,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 5.dp, vertical = 5.dp)
                    .onSizeChanged { rowWidthPx = it.width },
            ) {
                // Material You sliding capsule behind the active tab
                if (rowWidthPx > 0) {
                    val slotWidthPx = rowWidthPx.toFloat() / slotCount
                    val slotWidthDp = with(density) { slotWidthPx.toDp() }

                    Surface(
                        modifier = Modifier
                            // Float translation: integer offset made the
                            // spring tail move in visible 1px steps.
                            .graphicsLayer {
                                translationX = capsuleDir * animatedSlot * slotWidthPx
                                alpha = capsuleAlpha
                            }
                            .width(slotWidthDp)
                            .fillMaxHeight(),
                        shape = RoundedCornerShape(25.dp),
                        color = c.activeNavBg,
                    ) {}
                }

                // Crisp monoline icons + compact label over sliding capsule
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items.forEach { (tab, label) ->
                        val selected = tab == current
                        val iconTint by animateColorAsState(
                            targetValue = if (selected) c.activeNavInk else c.inkMuted,
                            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                            label = "navIconTint",
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(25.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = { onSelect(tab) },
                                )
                                .semantics { contentDescription = label },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                when (tab) {
                                    AppTab.HOME -> ReticleIcon(iconTint, filled = selected, size = 18.dp)
                                    AppTab.CONFIGS -> GlobeIcon(iconTint, size = 18.dp)
                                    AppTab.TELEGRAM -> TelegramPlaneIcon(iconTint, size = 18.dp)
                                    AppTab.SETTINGS -> SlidersIcon(iconTint, size = 18.dp)
                                }
                                Text(
                                    text = label,
                                    fontFamily = VazirmatnFontFamily,
                                    color = iconTint,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    style = TextStyle(
                                        lineHeight = 9.5.sp,
                                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                                        lineHeightStyle = LineHeightStyle(
                                            alignment = LineHeightStyle.Alignment.Center,
                                            trim = LineHeightStyle.Trim.Both,
                                        ),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Reusable spring-animated sliding capsule segmented control (Material You tonal thumb,
 * zero blur, zero gradients, auto-mirrors cleanly in RTL and LTR).
 */
@Composable
fun <T> SlidingGlassSegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 42.dp,
    fontSize: androidx.compose.ui.unit.TextUnit = 11.5.sp,
    useLiveBackdrop: Boolean = false,
    accentActiveBorder: Color? = null,
    pulseIndex: Int = -1,
) {
    if (options.isEmpty()) return
    val c = LocalSubColors.current
    val reducedMotion = LocalReducedMotion.current
    val density = LocalDensity.current

    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val capsuleDir = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    var rowWidthPx by remember { mutableIntStateOf(0) }
    val capsuleAlpha by animateFloatAsState(
        targetValue = if (rowWidthPx > 0) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "segmentedCapsuleAlpha",
    )
    val slotCount = options.size

    // Compose Modifier.offset automatically mirrors X in RTL, so selectedIndex aligns in both RTL & LTR.
    val animatedSlot by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = if (reducedMotion) snap() else spring(
            dampingRatio = 0.88f,
            stiffness = 450f,
        ),
        label = "slidingCapsuleSlot",
    )

    val outerRadius = height / 2f
    val innerPad = 3.dp
    val innerRadius = (height - innerPad * 2f) / 2f
    val trackColor = if (c.isDark) c.surface else c.surfaceElevated
    val thumbColor = if (c.isDark) c.activeNavBg else Color.White
    val activeTextColor = if (c.isDark) c.activeNavInk else c.accent

    Surface(
        modifier = modifier.height(height),
        shape = RoundedCornerShape(outerRadius),
        color = trackColor,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = innerPad, vertical = innerPad)
                .onSizeChanged { rowWidthPx = it.width },
        ) {
            if (rowWidthPx > 0) {
                val slotWidthPx = rowWidthPx.toFloat() / slotCount
                val slotWidthDp = with(density) { slotWidthPx.toDp() }

                Surface(
                    modifier = Modifier
                        .graphicsLayer {
                            translationX = capsuleDir * animatedSlot * slotWidthPx
                            alpha = capsuleAlpha
                        }
                        .width(slotWidthDp)
                        .fillMaxHeight(),
                    shape = RoundedCornerShape(innerRadius),
                    color = thumbColor,
                    shadowElevation = if (c.isDark) 0.dp else 1.5.dp,
                ) {}
            }

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                options.forEachIndexed { idx, (value, label) ->
                    val active = value == selected
                    val labelColor by animateColorAsState(
                        targetValue = if (active) activeTextColor else c.inkMuted,
                        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                        label = "segmentedLabelColor",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(innerRadius))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(value) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        // Label is centered on its own: no reserved dot slot
                        // in the layout (that pushed every label off-center
                        // and stole width, truncating e.g. "Scanner").
                        // Font padding is trimmed so glyphs sit exactly on
                        // the vertical center, and the size shrinks to fit
                        // instead of ellipsizing.
                        key(label, fontSize) {
                            var fittedSize by remember { mutableFloatStateOf(fontSize.value) }
                            Text(
                                text = label,
                                fontFamily = VazirmatnFontFamily,
                                color = labelColor,
                                fontSize = fittedSize.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                style = TextStyle(
                                    lineHeight = fittedSize.sp,
                                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                                    lineHeightStyle = LineHeightStyle(
                                        alignment = LineHeightStyle.Alignment.Center,
                                        trim = LineHeightStyle.Trim.Both,
                                    ),
                                ),
                                onTextLayout = { result ->
                                    if (result.hasVisualOverflow && fittedSize > 9f) {
                                        fittedSize = (fittedSize - 0.5f).coerceAtLeast(9f)
                                    }
                                },
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                        // Pulse dot overlays the segment edge; it never
                        // takes layout space, so the label stays centered
                        // whether the dot is shown or not.
                        if (idx == pulseIndex) {
                            val pulseInf = rememberInfiniteTransition(label = "segmentedPulse")
                            val pulseAlpha by pulseInf.animateFloat(
                                initialValue = 0.35f,
                                targetValue = 1f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                                    repeatMode = RepeatMode.Reverse,
                                ),
                                label = "segmentedPulseAlpha",
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .padding(start = 8.dp)
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(c.signalAmber.copy(alpha = if (reducedMotion) 1f else pulseAlpha)),
                            )
                        }
                    }
                }
            }
        }
    }
}


