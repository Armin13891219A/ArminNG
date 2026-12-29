package app.subscanner.android.ui.theme

import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import app.subscanner.android.R
import android.content.Context
import app.subscanner.android.core.AccentPreset
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.ThemeMode

/** Bundled offline DastkhatBar for crisp Persian & Latin UI typography on API 24+ (matching Windows). */
val DastkhatFontFamily = FontFamily(
    Font(R.font.dastkhat_regular, FontWeight.Normal),
    Font(R.font.dastkhat_medium, FontWeight.Medium),
    Font(R.font.dastkhat_semibold, FontWeight.SemiBold),
    Font(R.font.dastkhat_bold, FontWeight.Bold),
)

/** Backward-compatible alias so every screen inherits DastkhatBar. */
val VazirmatnFontFamily = DastkhatFontFamily

/**
 * Pure #000000 AMOLED Dark + Gallery Light tokens paired with real Material You dynamic colors
 * (API 31+ wallpaper palette) or user-selected manual AccentPreset palettes.
 * Zero blur, zero gradients.
 */
@Immutable
data class SubColors(
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val sheetSurface: Color,
    val surfaceElevated: Color,
    val dockSurface: Color,
    val glassLensTint: Color,
    val hairline: Color,
    val specularTop: Color,
    val specularBottom: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val primaryPill: Color,
    val primaryPillInk: Color,
    val accent: Color,
    val accentInk: Color,
    val accentContainer: Color,
    val accentOnContainer: Color,
    val signalAmber: Color,
    val signalAmberInk: Color,
    val statusGreen: Color,
    val statusRed: Color,
    val chipMuted: Color,
    val activeNavBg: Color,
    val activeNavInk: Color,
    val consoleBg: Color,
    val mapSurface: Color,
    val mapDot: Color,
)

private val FallbackDarkM3 = darkColorScheme(
    primary = Color(0xFFA8C7FA),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF0842A0),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = Color(0xFFC2E7FF),
    onSecondary = Color(0xFF003355),
    secondaryContainer = Color(0xFF1E2F4A),
    onSecondaryContainer = Color(0xFFD3E3FD),
)

private val FallbackLightM3 = lightColorScheme(
    primary = Color(0xFF0B57D0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF041E49),
    secondary = Color(0xFF00639B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC2E7FF),
    onSecondaryContainer = Color(0xFF001D35),
)

fun resolveAccentColorScheme(
    preset: AccentPreset,
    isDark: Boolean,
    context: Context,
): ColorScheme {
    return when (preset) {
        AccentPreset.MATERIAL_YOU -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else {
                if (isDark) FallbackDarkM3 else FallbackLightM3
            }
        }
        AccentPreset.BLUE -> if (isDark) FallbackDarkM3 else FallbackLightM3
        AccentPreset.EMERALD -> if (isDark) {
            darkColorScheme(
                primary = Color(0xFF6DD58C),
                onPrimary = Color(0xFF003915),
                primaryContainer = Color(0xFF0F5223),
                onPrimaryContainer = Color(0xFFC4EED0),
                secondaryContainer = Color(0xFF14351E),
                onSecondaryContainer = Color(0xFFC4EED0),
            )
        } else {
            lightColorScheme(
                primary = Color(0xFF146C2E),
                onPrimary = Color(0xFFFFFFFF),
                primaryContainer = Color(0xFFC4EED0),
                onPrimaryContainer = Color(0xFF072711),
                secondaryContainer = Color(0xFFC4EED0),
                onSecondaryContainer = Color(0xFF072711),
            )
        }
        AccentPreset.VIOLET -> if (isDark) {
            darkColorScheme(
                primary = Color(0xFFD0BCFF),
                onPrimary = Color(0xFF381E72),
                primaryContainer = Color(0xFF4F378B),
                onPrimaryContainer = Color(0xFFEADDFF),
                secondaryContainer = Color(0xFF32264A),
                onSecondaryContainer = Color(0xFFEADDFF),
            )
        } else {
            lightColorScheme(
                primary = Color(0xFF6750A4),
                onPrimary = Color(0xFFFFFFFF),
                primaryContainer = Color(0xFFEADDFF),
                onPrimaryContainer = Color(0xFF21005D),
                secondaryContainer = Color(0xFFE8DEF8),
                onSecondaryContainer = Color(0xFF1D192B),
            )
        }
        AccentPreset.ROSE -> if (isDark) {
            darkColorScheme(
                primary = Color(0xFFFF8FB1),
                onPrimary = Color(0xFF5D0F2E),
                primaryContainer = Color(0xFF7B1F43),
                onPrimaryContainer = Color(0xFFFFD9E3),
                secondaryContainer = Color(0xFF461B2C),
                onSecondaryContainer = Color(0xFFFFD9E3),
            )
        } else {
            lightColorScheme(
                primary = Color(0xFFB8295A),
                onPrimary = Color(0xFFFFFFFF),
                primaryContainer = Color(0xFFFFD9E3),
                onPrimaryContainer = Color(0xFF3E001A),
                secondaryContainer = Color(0xFFFFD9E3),
                onSecondaryContainer = Color(0xFF3E001A),
            )
        }
        AccentPreset.AMBER -> if (isDark) {
            darkColorScheme(
                primary = Color(0xFFFCD34D),
                onPrimary = Color(0xFF3F2B00),
                primaryContainer = Color(0xFF5A3F00),
                onPrimaryContainer = Color(0xFFFFEAB3),
                secondaryContainer = Color(0xFF3D2E0A),
                onSecondaryContainer = Color(0xFFFFEAB3),
            )
        } else {
            lightColorScheme(
                primary = Color(0xFF9A6700),
                onPrimary = Color(0xFFFFFFFF),
                primaryContainer = Color(0xFFFFEAB3),
                onPrimaryContainer = Color(0xFF2D1B00),
                secondaryContainer = Color(0xFFFFEAB3),
                onSecondaryContainer = Color(0xFF2D1B00),
            )
        }
        AccentPreset.CYAN -> if (isDark) {
            darkColorScheme(
                primary = Color(0xFF7AD7F0),
                onPrimary = Color(0xFF003640),
                primaryContainer = Color(0xFF004E5C),
                onPrimaryContainer = Color(0xFFC2F0FC),
                secondaryContainer = Color(0xFF10343D),
                onSecondaryContainer = Color(0xFFC2F0FC),
            )
        } else {
            lightColorScheme(
                primary = Color(0xFF006879),
                onPrimary = Color(0xFFFFFFFF),
                primaryContainer = Color(0xFFC2F0FC),
                onPrimaryContainer = Color(0xFF001F26),
                secondaryContainer = Color(0xFFC2F0FC),
                onSecondaryContainer = Color(0xFF001F26),
            )
        }
        AccentPreset.MONOCHROME -> if (isDark) {
            darkColorScheme(
                primary = Color(0xFFF4F4F6),
                onPrimary = Color(0xFF09090B),
                primaryContainer = Color(0xFF27272E),
                onPrimaryContainer = Color(0xFFFAFAFC),
                secondaryContainer = Color(0xFF23232A),
                onSecondaryContainer = Color(0xFFFAFAFC),
            )
        } else {
            lightColorScheme(
                primary = Color(0xFF09090B),
                onPrimary = Color(0xFFFAFAFC),
                primaryContainer = Color(0xFFE6E6EC),
                onPrimaryContainer = Color(0xFF09090B),
                secondaryContainer = Color(0xFFE6E6EC),
                onSecondaryContainer = Color(0xFF09090B),
            )
        }
    }
}

private fun buildSubColors(isDark: Boolean, m3: ColorScheme): SubColors {
    return if (isDark) {
        val accent = m3.primary
        val surface = lerp(Color(0xFF0F0F12), accent, 0.055f)
        val surfaceElevated = lerp(Color(0xFF18181D), accent, 0.08f)
        val sheetSurface = lerp(Color(0xFF09090B), accent, 0.035f)
        val dockBase = lerp(Color(0xFF0E0E11), accent, 0.06f)
        val hairline = lerp(Color(0xFF1E1E24), accent, 0.075f)
        val consoleBg = lerp(Color(0xFF070709), accent, 0.03f)
        SubColors(
            isDark = true,
            canvas = Color(0xFF000000),              // True pure pitch black (#000000 AMOLED)
            surface = surface,
            sheetSurface = sheetSurface,
            surfaceElevated = surfaceElevated,
            dockSurface = dockBase.copy(alpha = 0.96f),
            glassLensTint = m3.secondaryContainer,
            hairline = hairline,
            specularTop = Color(0x1CFFFFFF),
            specularBottom = Color(0x08FFFFFF),
            inkPrimary = Color(0xFFFAFAFC),
            inkSecondary = lerp(Color(0xFFA0A0AC), accent, 0.07f),
            inkMuted = lerp(Color(0xFF6B6B78), accent, 0.055f),
            primaryPill = m3.primary,
            primaryPillInk = m3.onPrimary,
            accent = m3.primary,
            accentInk = m3.onPrimary,
            accentContainer = m3.primaryContainer,
            accentOnContainer = m3.onPrimaryContainer,
            signalAmber = Color(0xFFF59E0B),         // Strictly semantic: connecting / warning
            signalAmberInk = Color(0xFF141004),
            statusGreen = Color(0xFF22C55E),         // Strictly semantic: connected / fast ping
            statusRed = Color(0xFFEF4444),           // Strictly semantic: error / delete
            chipMuted = surfaceElevated,
            activeNavBg = m3.secondaryContainer,
            activeNavInk = m3.onSecondaryContainer,
            consoleBg = consoleBg,
            mapSurface = surface,
            mapDot = hairline,
        )
    } else {
        val accent = m3.primary
        val canvas = lerp(Color(0xFFFFFFFF), accent, 0.015f)
        val surface = lerp(Color(0xFFF3F3F7), accent, 0.045f)
        val surfaceElevated = lerp(Color(0xFFEAEAF0), accent, 0.07f)
        val hairline = lerp(Color(0xFFE4E4EC), accent, 0.08f)
        SubColors(
            isDark = false,
            canvas = canvas,
            surface = surface,
            sheetSurface = Color(0xFFFFFFFF),
            surfaceElevated = surfaceElevated,
            dockSurface = surface.copy(alpha = 0.97f),
            glassLensTint = Color(0xFFFFFFFF),
            hairline = hairline,
            specularTop = Color(0xFFFFFFFF),
            specularBottom = Color(0x40D0D0D8),
            inkPrimary = Color(0xFF0A0A0E),
            inkSecondary = lerp(Color(0xFF4B4B57), accent, 0.08f),
            inkMuted = lerp(Color(0xFF848492), accent, 0.06f),
            primaryPill = m3.primary,
            primaryPillInk = m3.onPrimary,
            accent = m3.primary,
            accentInk = m3.onPrimary,
            accentContainer = m3.primaryContainer,
            accentOnContainer = m3.onPrimaryContainer,
            signalAmber = Color(0xFFD97706),
            signalAmberInk = Color(0xFFFFFFFF),
            statusGreen = Color(0xFF16A34A),
            statusRed = Color(0xFFDC2626),
            chipMuted = surfaceElevated,
            activeNavBg = m3.secondaryContainer,
            activeNavInk = m3.onSecondaryContainer,
            consoleBg = lerp(Color(0xFFF1F1F5), accent, 0.03f),
            mapSurface = surface,
            mapDot = hairline,
        )
    }
}

private val DefaultDarkSubColors = buildSubColors(isDark = true, m3 = FallbackDarkM3)

val LocalSubColors = staticCompositionLocalOf { DefaultDarkSubColors }
val LocalReducedMotion = staticCompositionLocalOf { false }

private fun buildTypography(isRtl: Boolean): Typography {
    val trackTight = if (isRtl) 0.sp else (-0.4).sp
    val trackLabel = if (isRtl) 0.sp else 0.5.sp
    return Typography(
        headlineLarge = TextStyle(
            fontFamily = VazirmatnFontFamily,
            fontSize = 28.sp,
            lineHeight = 38.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = trackTight,
        ),
        headlineSmall = TextStyle(
            fontFamily = VazirmatnFontFamily,
            fontSize = 21.sp,
            lineHeight = 30.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = trackTight,
        ),
        titleMedium = TextStyle(
            fontFamily = VazirmatnFontFamily,
            fontSize = 15.sp,
            lineHeight = 23.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        bodyMedium = TextStyle(
            fontFamily = VazirmatnFontFamily,
            fontSize = 14.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Normal,
        ),
        bodySmall = TextStyle(
            fontFamily = VazirmatnFontFamily,
            fontSize = 12.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Normal,
        ),
        labelMedium = TextStyle(
            fontFamily = VazirmatnFontFamily,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = trackLabel,
        ),
    )
}

@Composable
fun SubScannerTheme(
    themeMode: ThemeMode,
    language: AppLanguage,
    accentPreset: AccentPreset = AccentPreset.MATERIAL_YOU,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }
    val context = LocalContext.current
    val baseM3 = remember(context, useDark, accentPreset) {
        resolveAccentColorScheme(accentPreset, useDark, context)
    }
    val subColors = remember(baseM3, useDark) { buildSubColors(useDark, baseM3) }
    val isRtl = language == AppLanguage.FA
    val layoutDir = if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr

    val reducedMotion = remember(context) {
        runCatching { !ValueAnimator.areAnimatorsEnabled() }.getOrDefault(false)
    }

    val materialColors = remember(baseM3, subColors) {
        baseM3.copy(
            background = subColors.canvas,
            surface = subColors.surface,
            surfaceVariant = subColors.surfaceElevated,
            onBackground = subColors.inkPrimary,
            onSurface = subColors.inkPrimary,
            primary = subColors.accent,
            onPrimary = subColors.accentInk,
            primaryContainer = subColors.accentContainer,
            onPrimaryContainer = subColors.accentOnContainer,
            secondaryContainer = subColors.activeNavBg,
            onSecondaryContainer = subColors.activeNavInk,
            outline = subColors.hairline,
            error = subColors.statusRed,
        )
    }

    CompositionLocalProvider(
        LocalSubColors provides subColors,
        LocalReducedMotion provides reducedMotion,
        LocalLayoutDirection provides layoutDir,
        LocalStrings provides Strings.forLanguage(language),
    ) {
        MaterialTheme(
            colorScheme = materialColors,
            typography = buildTypography(isRtl),
            content = content,
        )
    }
}
