package app.subscanner.android.ui.components

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared live backdrop state used to refract real underlying screen pixels through Liquid Glass
 * surfaces (zero Gaussian blur — crisp Snell's law meniscus bending + chromatic dispersion).
 */
@Immutable
data class GlassBackdropState(
    val layer: GraphicsLayer?,
    val rootOffset: Offset = Offset.Zero,
)

val LocalGlassBackdrop = staticCompositionLocalOf { GlassBackdropState(layer = null) }
val LocalOpticalBgBackdrop = staticCompositionLocalOf { GlassBackdropState(layer = null) }

/**
 * Real AGSL Liquid Glass shader (Android 13+ / API 33+).
 *
 * Physics:
 * - Zero Gaussian blur: underlying pixels remain razor sharp across the flat optical center.
 * - Rounded-rect Signed Distance Field (sdRoundedBox) computes an exact analytic surface normal.
 * - Curved meniscus bezel bends background pixels via Snell-inspired displacement along the normal.
 * - Subtle RGB chromatic dispersion splits R/G/B indices exclusively along the curved perimeter.
 * - Dual-lobe Fresnel specular lighting + razor-thin edge meniscus highlight gives true watch-crystal depth.
 */
private const val LIQUID_GLASS_AGSL = """
    uniform shader content;
    uniform float2 uSize;
    uniform float uRadius;
    uniform float uBezel;
    uniform float uRefract;
    uniform float uDispersion;
    uniform float4 uTint;
    uniform float uIsDark;

    float sdRoundedBox(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + float2(r);
        return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    }

    float2 boxNormal(float2 p, float2 b, float r) {
        float e = 1.0;
        float dx = sdRoundedBox(p + float2(e, 0.0), b, r) - sdRoundedBox(p - float2(e, 0.0), b, r);
        float dy = sdRoundedBox(p + float2(0.0, e), b, r) - sdRoundedBox(p - float2(0.0, e), b, r);
        float2 g = float2(dx, dy);
        float len = length(g);
        return len > 0.0001 ? (g / len) : float2(0.0, -1.0);
    }

    half4 main(float2 fragCoord) {
        float2 halfSize = uSize * 0.5;
        float2 p = fragCoord - halfSize;
        float radius = min(uRadius, min(halfSize.x, halfSize.y));
        float sd = sdRoundedBox(p, halfSize, radius);

        if (sd > 0.0) {
            return half4(0.0);
        }

        float d = -sd; // distance inward from edge
        float bezel = max(uBezel, 1.0);
        float t = clamp(1.0 - d / bezel, 0.0, 1.0);

        // Convex liquid meniscus curve: flat optical center, steep bending at outer lip.
        float profile = t * t * (0.4 + 0.6 * t);
        float2 n = boxNormal(p, halfSize, radius);

        // Clamp sample coords strictly inside content bounds to avoid edge bleed.
        float2 maxCoord = max(uSize - float2(1.0), float2(1.0));
        float2 disp = n * (profile * uRefract);

        // Chromatic RGB dispersion exclusively along the curved bezel (true prism fringe).
        float fringe = uDispersion * profile;
        float2 uvR = clamp(fragCoord - disp * (1.0 + fringe), float2(0.0), maxCoord);
        float2 uvG = clamp(fragCoord - disp, float2(0.0), maxCoord);
        float2 uvB = clamp(fragCoord - disp * (1.0 - fringe), float2(0.0), maxCoord);

        half4 cR = content.eval(uvR);
        half4 cG = content.eval(uvG);
        half4 cB = content.eval(uvB);
        float3 refracted = float3(cR.r, cG.g, cB.b);

        // Subtle crystal volume at inner meniscus edge (kept minimal on light theme so glass never looks muddy gray).
        float edgeShade = profile * (uIsDark > 0.5 ? 0.12 : 0.025);
        refracted *= (1.0 - edgeShade);

        // Light optical tint (no foggy milkiness / zero blur).
        float3 col = mix(refracted, uTint.rgb, uTint.a);

        // Directional Fresnel dual-lobe specular reflection (top-left sun + faint bottom-right caustic).
        float2 keyLight = normalize(float2(-0.55, -0.83));
        float2 fillLight = normalize(float2(0.62, 0.78));
        float specKey = pow(max(dot(n, keyLight), 0.0), 4.0);
        float specFill = pow(max(dot(n, fillLight), 0.0), 5.0);

        float rimBand = smoothstep(2.6, 0.0, d);
        float outerLip = smoothstep(1.3, 0.0, d);
        float bezelGlow = smoothstep(bezel, 0.0, d) * pow(t, 1.8);

        // Prismatic micro-tint along specular rim (cool cyan-white key, warm amber-ivory bounce).
        float3 keyColor = float3(0.95, 0.98, 1.0);
        float3 fillColor = float3(1.0, 0.93, 0.78);

        float rimStrength = uIsDark > 0.5 ? 0.58 : 0.72;
        float bodySpec = uIsDark > 0.5 ? 0.14 : 0.22;

        col += keyColor * (rimBand * specKey * rimStrength + bezelGlow * specKey * bodySpec);
        col += fillColor * (rimBand * specFill * (rimStrength * 0.55) + bezelGlow * specFill * (bodySpec * 0.65));

        // Razor-thin continuous glass edge meniscus line.
        col += float3(1.0) * (outerLip * (uIsDark > 0.5 ? 0.22 : 0.42));

        // Subtle chromatic caustic glint on opposite curved corners.
        float cornerPrism = rimBand * pow(abs(n.x * n.y) * 2.0, 1.8);
        col.r += cornerPrism * (n.x > 0.0 ? 0.025 : 0.008);
        col.b += cornerPrism * (n.x < 0.0 ? 0.030 : 0.008);

        return half4(clamp(col, 0.0, 1.0), 1.0);
    }
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun buildLiquidGlassRenderEffect(
    widthPx: Float,
    heightPx: Float,
    radiusPx: Float,
    bezelPx: Float,
    refractPx: Float,
    dispersion: Float,
    tint: Color,
    isDark: Boolean,
): RenderEffect {
    val shader = RuntimeShader(LIQUID_GLASS_AGSL).apply {
        setFloatUniform("uSize", widthPx.coerceAtLeast(2f), heightPx.coerceAtLeast(2f))
        setFloatUniform("uRadius", radiusPx)
        setFloatUniform("uBezel", bezelPx)
        setFloatUniform("uRefract", refractPx)
        setFloatUniform("uDispersion", dispersion)
        setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
        setFloatUniform("uIsDark", if (isDark) 1f else 0f)
    }
    return RenderEffect.createRuntimeShaderEffect(shader, "content")
}

/**
 * Crisp zero-blur architectural background grid & optical contour lines placed beneath content so
 * Liquid Glass refraction and edge dispersion are clearly visible even on quiet/idle screens.
 */
@Composable
fun CrispOpticalBackdrop(
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val gridStep = 34.dp.toPx()
        val lineColor = if (isDark) Color(0xFFFFFFFF).copy(alpha = 0.032f) else Color(0xFF101014).copy(alpha = 0.045f)
        val accentArc = if (isDark) Color(0xFFEAB308).copy(alpha = 0.13f) else Color(0xFFD99E00).copy(alpha = 0.18f)
        val ivoryArc = if (isDark) Color(0xFFF4EFE2).copy(alpha = 0.075f) else Color(0xFF101014).copy(alpha = 0.06f)

        // Sharp thin geometric grid (zero blur — keeps optical refraction visibly crisp!)
        var x = 0f
        while (x <= w) {
            drawLine(lineColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
            x += gridStep
        }
        var y = 0f
        while (y <= h) {
            drawLine(lineColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
            y += gridStep
        }

        // Sharp precision radial contour rings (subtle aerospace/watch-dial aesthetic)
        val topCenter = Offset(w * 0.5f, h * 0.24f)
        drawCircle(ivoryArc, radius = w * 0.34f, center = topCenter, style = Stroke(width = 1.dp.toPx()))
        drawCircle(accentArc, radius = w * 0.50f, center = topCenter, style = Stroke(width = 1.2.dp.toPx()))
        drawCircle(ivoryArc.copy(alpha = ivoryArc.alpha * 0.85f), radius = w * 0.72f, center = topCenter, style = Stroke(width = 1.dp.toPx()))
        // Subtle diagonal optical rays behind the circular Liquid Glass power housing & cards
        val diagColor = if (isDark) Color(0xFFF4EFE2).copy(alpha = 0.042f) else Color(0xFF101014).copy(alpha = 0.048f)
        drawLine(diagColor, Offset(0f, topCenter.y - w * 0.42f), Offset(w, topCenter.y + w * 0.42f), strokeWidth = 1.dp.toPx())
        drawLine(diagColor, Offset(w, topCenter.y - w * 0.42f), Offset(0f, topCenter.y + w * 0.42f), strokeWidth = 1.dp.toPx())

        // Mid-screen curved optical arc sitting behind the VPN quick-options & server selector glass cards
        val midArc = Path().apply {
            moveTo(-w * 0.08f, h * 0.56f)
            quadraticTo(w * 0.5f, h * 0.48f, w * 1.08f, h * 0.56f)
        }
        drawPath(midArc, ivoryArc, style = Stroke(width = 1.1.dp.toPx()))

        // Lower curved meridian arc running cleanly behind the floating Liquid Glass dock
        val bottomArc = Path().apply {
            moveTo(-w * 0.1f, h * 0.90f)
            quadraticTo(w * 0.5f, h * 0.79f, w * 1.1f, h * 0.90f)
        }
        drawPath(bottomArc, accentArc, style = Stroke(width = 1.2.dp.toPx()))
        val bottomArc2 = Path().apply {
            moveTo(-w * 0.1f, h * 0.94f)
            quadraticTo(w * 0.5f, h * 0.84f, w * 1.1f, h * 0.94f)
        }
        drawPath(bottomArc2, ivoryArc, style = Stroke(width = 1.dp.toPx()))
    }
}

/**
 * True optical Liquid Glass surface:
 * - On Android 13+ (API 33+) when [LocalGlassBackdrop] is supplied, samples the REAL live
 *   underlying pixels through our AGSL refraction + RGB chromatic dispersion shader (zero blur!).
 * - On API 24–32 (or inside modal sheets with no backdrop), draws an ultra-clear zero-blur
 *   meniscus shell with Fresnel dual-lobe specular highlights and subtle prismatic corner rim.
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    refractDp: Dp = 9.dp,
    bezelDp: Dp = 18.dp,
    dispersion: Float = 0.08f,
    tintColor: Color,
    isDark: Boolean,
    useLiveBackdrop: Boolean = true,
    backdropOverride: GlassBackdropState? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val backdrop = backdropOverride ?: LocalGlassBackdrop.current
    val shape = RoundedCornerShape(cornerRadius)
    var myRootOffset by remember { mutableStateOf(Offset.Zero) }
    var surfaceSize by remember { mutableStateOf(Size.Zero) }

    val canUseAgsl = useLiveBackdrop &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        backdrop.layer != null

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                myRootOffset = coords.positionInRoot()
                surfaceSize = Size(coords.size.width.toFloat(), coords.size.height.toFloat())
            }
            .clip(shape),
    ) {
        if (canUseAgsl && surfaceSize.width > 2f && surfaceSize.height > 2f) {
            val layer = backdrop.layer!!
            val radiusPx = with(density) { cornerRadius.toPx() }
            val bezelPx = with(density) { bezelDp.toPx() }
            val refractPx = with(density) { refractDp.toPx() }
            val dx = myRootOffset.x - backdrop.rootOffset.x
            val dy = myRootOffset.y - backdrop.rootOffset.y

            // Cache the shader/effect: rebuilding a RuntimeShader inside the
            // graphicsLayer block allocated a new effect on every frame the
            // surface moved (scroll, sheet or keyboard animation), which
            // dropped frames across every glass surface on screen.
            val glassEffect = remember(
                surfaceSize, radiusPx, bezelPx, refractPx, dispersion, tintColor, isDark,
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    buildLiquidGlassRenderEffect(
                        widthPx = surfaceSize.width,
                        heightPx = surfaceSize.height,
                        radiusPx = radiusPx,
                        bezelPx = bezelPx,
                        refractPx = refractPx,
                        dispersion = dispersion,
                        tint = tintColor,
                        isDark = isDark,
                    ).asComposeRenderEffect()
                } else {
                    null
                }
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        clip = true
                        this.shape = shape
                        renderEffect = glassEffect
                    }
                    .drawWithContent {
                        translate(left = -dx, top = -dy) {
                            drawLayer(layer)
                        }
                    },
            )
        } else {
            // Crisp non-blurred optical fallback using solid translucent tint + solid hairline rim (zero blur, zero gradients)
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(tintColor)
                    .drawWithCache {
                        val r = with(density) { cornerRadius.toPx() }.coerceAtMost(size.minDimension / 2f)
                        val strokeOuter = 1.dp.toPx()
                        val strokeInner = 0.75.dp.toPx()
                        val outerColor = Color(0xFFFFFFFF).copy(alpha = if (isDark) 0.20f else 0.55f)
                        val innerColor = Color(0xFFFFFFFF).copy(alpha = if (isDark) 0.06f else 0.18f)
                        onDrawBehind {
                            drawRoundRect(
                                color = innerColor,
                                topLeft = Offset(1.5.dp.toPx(), 1.5.dp.toPx()),
                                size = Size((size.width - 3.dp.toPx()).coerceAtLeast(0f), (size.height - 3.dp.toPx()).coerceAtLeast(0f)),
                                cornerRadius = CornerRadius((r - 1.dp.toPx()).coerceAtLeast(0f)),
                                style = Stroke(width = strokeInner),
                            )
                            drawRoundRect(
                                color = outerColor,
                                topLeft = Offset(strokeOuter / 2f, strokeOuter / 2f),
                                size = Size((size.width - strokeOuter).coerceAtLeast(0f), (size.height - strokeOuter).coerceAtLeast(0f)),
                                cornerRadius = CornerRadius(r, r),
                                style = Stroke(width = strokeOuter),
                            )
                        }
                    },
            )
        }

        // Foreground content sits crisply above the refracted glass layer
        content()
    }
}
