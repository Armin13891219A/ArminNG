package app.subscanner.android.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.subscanner.android.BuildConfig
import app.subscanner.android.core.AccentPreset
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.DnsPreset
import app.subscanner.android.core.LogLevel
import app.subscanner.android.core.RoutingMode
import app.subscanner.android.core.ScanSettings
import app.subscanner.android.core.ScanUiState
import app.subscanner.android.core.SplitTunnelMode
import app.subscanner.android.core.ThemeMode
import app.subscanner.android.core.UpdateUiState
import app.subscanner.android.firefox.FirefoxUiState
import app.subscanner.android.ui.components.AppsIcon
import app.subscanner.android.ui.components.AviationChip
import app.subscanner.android.ui.components.CheckIcon
import app.subscanner.android.ui.components.ChevronEndIcon
import app.subscanner.android.ui.components.CopyIcon
import app.subscanner.android.ui.components.DownloadIcon
import app.subscanner.android.ui.components.MachinedCard
import app.subscanner.android.ui.components.MinimalEmptyState
import app.subscanner.android.ui.components.PrimaryPillButton
import app.subscanner.android.ui.components.RulerSlider
import app.subscanner.android.ui.components.ShieldCheckIcon
import app.subscanner.android.ui.components.SlidingGlassSegmentedControl
import app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator
import app.subscanner.android.ui.components.WavyLinearProgressIndicator
import app.subscanner.android.ui.components.buildCookiePath
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily
import app.subscanner.android.ui.theme.resolveAccentColorScheme
import kotlin.math.roundToInt

@Composable
fun LogsScreen(
    state: ScanUiState,
    onCopyLogs: () -> Unit,
    onExportSanitizedLogs: () -> Unit,
    onClearLogs: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val isFa = state.settings.language == AppLanguage.FA
    val listState = rememberLazyListState()

    // Track last log entry as well as size so auto-scroll keeps working after reaching the 260-line cap
    val lastEntry = state.logs.lastOrNull()
    LaunchedEffect(lastEntry, state.logs.size) {
        if (state.logs.isNotEmpty()) {
            listState.animateScrollToItem(state.logs.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = s.logsTitle,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = s.linesCount(state.logs.size),
                    style = TextStyle(fontFamily = VazirmatnFontFamily, color = c.inkMuted, fontSize = 12.sp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MachinedCard(
                    modifier = Modifier
                        .height(38.dp)
                        .clickable(enabled = state.logs.isNotEmpty(), onClick = onExportSanitizedLogs),
                    cornerRadius = 10.dp,
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxHeight().padding(horizontal = 11.dp),
                    ) {
                        Text(
                            if (isFa) "گزارش امن" else "Safe log",
                            fontFamily = VazirmatnFontFamily,
                            color = c.accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                MachinedCard(
                    modifier = Modifier
                        .size(38.dp)
                        .clickable(enabled = state.logs.isNotEmpty(), onClick = onCopyLogs),
                    cornerRadius = 10.dp,
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        CopyIcon(color = c.inkPrimary, size = 15.dp)
                    }
                }
                MachinedCard(
                    modifier = Modifier
                        .height(38.dp)
                        .clickable(enabled = state.logs.isNotEmpty(), onClick = onClearLogs),
                    cornerRadius = 10.dp,
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxHeight().padding(horizontal = 14.dp),
                    ) {
                        Text(
                            s.clearLogs,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))

        if (state.logs.isEmpty()) {
            MinimalEmptyState(
                title = s.emptyLogsTitle,
                subtitle = s.emptyLogsSubtitle,
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .background(c.canvas),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                items(state.logs) { entry ->
                    val dotColor = when (entry.level) {
                        LogLevel.OK -> c.statusGreen
                        LogLevel.WARN -> c.signalAmber
                        LogLevel.ERR -> c.statusRed
                        LogLevel.INFO -> c.inkMuted.copy(alpha = 0.55f)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 0.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.width(18.dp),
                        ) {
                            Spacer(Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(26.dp)
                                    .background(c.hairline),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = entry.message,
                            style = TextStyle(
                                color = when (entry.level) {
                                    LogLevel.ERR -> c.statusRed
                                    LogLevel.WARN -> c.signalAmber
                                    else -> c.inkPrimary.copy(alpha = 0.90f)
                                },
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 18.sp,
                            ),
                            modifier = Modifier.weight(1f).padding(bottom = 12.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = entry.timestamp,
                                style = TextStyle(
                                    color = c.inkMuted,
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

private enum class SettingsTab { GENERAL, VPN, SCANNER }

@Composable
fun SettingsScreen(
    state: ScanUiState,
    updateState: UpdateUiState,
    fxState: FirefoxUiState,
    onOpenFirefox: () -> Unit,
    onUpdateSettings: ((ScanSettings) -> ScanSettings) -> Unit,
    onOpenSplitTunnel: () -> Unit,
    onOpenSystemVpnSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onCheckUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenDriveFolder: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    signerFingerprint: String,
    onCopyFingerprint: () -> Unit,
    showMigrationBanner: Boolean,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current
    val isFa = state.settings.language == AppLanguage.FA
    val cfg = state.settings
    var settingsTab by rememberSaveable { mutableStateOf(SettingsTab.GENERAL) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = s.settingsTitle,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            SlidingGlassSegmentedControl(
                options = listOf(
                    SettingsTab.GENERAL to s.settingsTabGeneral,
                    SettingsTab.VPN to s.modeVpn,
                    SettingsTab.SCANNER to s.modeScanner,
                ),
                selected = settingsTab,
                onSelect = { settingsTab = it },
                modifier = Modifier.fillMaxWidth(),
                height = 44.dp,
                fontSize = 12.5.sp,
                accentActiveBorder = c.accent.copy(alpha = 0.55f),
            )
        }

        Crossfade(
            targetState = settingsTab,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 150),
            modifier = Modifier.fillMaxSize(),
            label = "settingsTabFade",
        ) { tab ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Transparent),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 124.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (tab) {
                    SettingsTab.GENERAL -> {
                        if (showMigrationBanner) {
                            item {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    color = c.signalAmber.copy(alpha = if (c.isDark) 0.14f else 0.10f),
                                    border = BorderStroke(1.dp, c.signalAmber.copy(alpha = 0.45f)),
                                ) {
                                    Text(
                                        text = if (isFa) {
                                            "نسخه دیباگ: برای انتقال تنظیمات و کانفیگ‌ها به نسخه رسمی Release از «بکاپ رمزدار» زیر استفاده کنید."
                                        } else {
                                            "Debug build: export an Encrypted Backup below to migrate configs cleanly to official Release builds."
                                        },
                                        modifier = Modifier.padding(14.dp),
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.signalAmber,
                                        fontSize = 12.sp,
                                        lineHeight = 19.sp,
                                    )
                                }
                            }
                        }

                        // Appearance & Language
                        item {
                            SectionCard(title = s.appearanceSection) {
                                Text(
                                    text = s.themeLabel,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(8.dp))
                                SegmentedPicker(
                                    options = listOf(
                                        ThemeMode.DARK to s.themeDark,
                                        ThemeMode.LIGHT to s.themeLight,
                                        ThemeMode.SYSTEM to s.themeSystem,
                                    ),
                                    selected = cfg.themeMode,
                                    onSelect = { tm -> onUpdateSettings { it.copy(themeMode = tm) } },
                                )

                                Spacer(Modifier.height(16.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = s.accentLabel,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = s.accentPresetName(cfg.accentPreset),
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.accent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(AccentPreset.entries, key = { it.name }) { preset ->
                                        val selected = cfg.accentPreset == preset
                                        val tone = remember(preset, c.isDark, context) {
                                            resolveAccentColorScheme(preset, c.isDark, context)
                                        }
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(5.dp),
                                            modifier = Modifier
                                                .width(56.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .clickable { onUpdateSettings { it.copy(accentPreset = preset) } }
                                                .padding(vertical = 4.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier.size(44.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Canvas(modifier = Modifier.fillMaxSize()) {
                                                    val cx = size.width * 0.5f
                                                    val cy = size.height * 0.5f
                                                    if (selected) {
                                                        val ring = buildCookiePath(cx, cy, size.minDimension * 0.47f, lobes = 8, depth = 0.11f)
                                                        drawPath(ring, tone.primary, style = Stroke(width = 2.2.dp.toPx()))
                                                    }
                                                    val fill = buildCookiePath(cx, cy, size.minDimension * 0.35f, lobes = 8, depth = 0.11f)
                                                    drawPath(fill, tone.primary)
                                                }
                                                if (selected) {
                                                    CheckIcon(color = tone.onPrimary, size = 14.dp)
                                                }
                                            }
                                            Text(
                                                text = s.accentPresetName(preset),
                                                fontFamily = VazirmatnFontFamily,
                                                color = if (selected) c.inkPrimary else c.inkMuted,
                                                fontSize = 10.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }

                                Spacer(Modifier.height(16.dp))
                                Text(
                                    text = s.languageLabel,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(8.dp))
                                SegmentedPicker(
                                    options = listOf(
                                        AppLanguage.FA to "فارسی",
                                        AppLanguage.EN to "English",
                                    ),
                                    selected = cfg.language,
                                    onSelect = { lang -> onUpdateSettings { it.copy(language = lang) } },
                                )
                            }
                        }

                        // Encrypted Backup & Restore
                        item {
                            SectionCard(title = if (isFa) "پشتیبان‌گیری رمزدار" else "Encrypted Backup") {
                                Text(
                                    text = if (isFa) {
                                        "ذخیره یا بازیابی امن همه منابع، ساب‌های شخصی، نودهای منتخب و تنظیمات (AES-256-GCM)."
                                    } else {
                                        "Securely export or restore all sources, private subs, pinned nodes, and settings (AES-256-GCM)."
                                    },
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                )
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    SettingsActionChip(
                                        text = if (isFa) "خروجی بکاپ" else "Export backup",
                                        onClick = onExportBackup,
                                        highlighted = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    SettingsActionChip(
                                        text = if (isFa) "بازگردانی بکاپ" else "Restore backup",
                                        onClick = onImportBackup,
                                        highlighted = false,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        // App Updates
                        item {
                            SectionCard(title = s.updatesSection) {
                                Text(
                                    text = s.currentVersionLabel(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = s.driveSourceNote,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.5.sp,
                                    lineHeight = 18.sp,
                                )
                                Spacer(Modifier.height(12.dp))

                                when (updateState) {
                                    is UpdateUiState.Checking -> {
                                        Text(
                                            text = s.checkingUpdate,
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.accent,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                            WavyIndeterminateProgressIndicator(
                                                color = c.accent,
                                                trackColor = c.surfaceElevated,
                                                strokeWidth = 3.4.dp,
                                                wavelength = 24.dp,
                                                amplitude = 2.4.dp,
                                            )
                                        }
                                    }
                                    is UpdateUiState.Downloading -> {
                                        val pct = (updateState.progress * 100f).roundToInt().coerceIn(0, 100)
                                        Text(
                                            text = s.downloadingUpdate(pct),
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.accent,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                            WavyLinearProgressIndicator(
                                                progress = updateState.progress,
                                                color = c.accent,
                                                trackColor = c.surfaceElevated,
                                                strokeWidth = 3.8.dp,
                                                wavelength = 24.dp,
                                                amplitude = 2.4.dp,
                                                animated = true,
                                            )
                                        }
                                    }
                                    is UpdateUiState.Verifying -> {
                                        Text(
                                            text = s.verifyingUpdate,
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.signalAmber,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                            WavyIndeterminateProgressIndicator(
                                                color = c.signalAmber,
                                                trackColor = c.surfaceElevated,
                                                strokeWidth = 3.4.dp,
                                                wavelength = 24.dp,
                                                amplitude = 2.4.dp,
                                            )
                                        }
                                    }
                                    is UpdateUiState.Available -> {
                                        Text(
                                            text = s.updateAvailable(updateState.manifest.versionName),
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.statusGreen,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        if (updateState.manifest.releaseNotes.isNotBlank()) {
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = updateState.manifest.releaseNotes,
                                                fontFamily = VazirmatnFontFamily,
                                                color = c.inkSecondary,
                                                fontSize = 11.5.sp,
                                                lineHeight = 18.sp,
                                            )
                                        }
                                        Spacer(Modifier.height(10.dp))
                                        PrimaryPillButton(
                                            text = s.installNewVersion,
                                            onClick = onInstallUpdate,
                                            containerColor = c.accent,
                                            contentColor = c.accentInk,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    is UpdateUiState.ReadyToInstall -> {
                                        Text(
                                            text = if (updateState.needsUnknownSources) s.allowUnknownSourcesHint else s.updateReadyHint,
                                            fontFamily = VazirmatnFontFamily,
                                            color = if (updateState.needsUnknownSources) c.signalAmber else c.statusGreen,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            lineHeight = 19.sp,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        PrimaryPillButton(
                                            text = s.installNewVersion,
                                            onClick = onInstallUpdate,
                                            containerColor = c.statusGreen,
                                            contentColor = Color.White,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    is UpdateUiState.UpToDate -> {
                                        Text(
                                            text = s.upToDate(updateState.versionName),
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.statusGreen,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        SettingsActionRowButton(
                                            text = s.checkUpdate,
                                            onClick = onCheckUpdate,
                                        ) {
                                            DownloadIcon(color = c.accent, size = 16.dp)
                                        }
                                    }
                                    is UpdateUiState.Failed -> {
                                        Text(
                                            text = s.updateFailed(updateState.message),
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.statusRed,
                                            fontSize = 12.sp,
                                            lineHeight = 18.sp,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            SettingsActionChip(
                                                text = s.checkUpdate,
                                                onClick = onCheckUpdate,
                                                highlighted = true,
                                                modifier = Modifier.weight(1f),
                                            )
                                            SettingsActionChip(
                                                text = s.openDriveFolder,
                                                onClick = onOpenDriveFolder,
                                                highlighted = false,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                    UpdateUiState.Idle -> {
                                        SettingsActionRowButton(
                                            text = s.checkUpdate,
                                            onClick = onCheckUpdate,
                                        ) {
                                            DownloadIcon(color = c.accent, size = 16.dp)
                                        }
                                    }
                                }
                            }
                        }

                        // About & Signer Fingerprint
                        item {
                            SectionCard(title = if (isFa) "درباره و امضای دیجیتال" else "About & Signature") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "ArminNg v${BuildConfig.VERSION_NAME}",
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            text = "${s.aboutCore} · ${state.xrayVersion}",
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkMuted,
                                            fontSize = 11.5.sp,
                                        )
                                    }
                                    AviationChip(text = s.tlsStatusBadge, highlighted = true)
                                }
                                Spacer(Modifier.height(12.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(onClick = onCopyFingerprint)
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                        Text(
                                            text = if (isFa) "اثر انگشت امضای APK (SHA-256)" else "APK Signer SHA-256",
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkSecondary,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                            Text(
                                                text = signerFingerprint,
                                                color = c.inkMuted,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    CopyIcon(color = c.accent, size = 16.dp)
                                }
                            }
                        }
                    }

                    SettingsTab.VPN -> {
                        item {
                            SectionCard(title = s.vpnSection) {
                                Text(
                                    s.routingModeLabel,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(8.dp))
                                SegmentedPicker(
                                    options = listOf(
                                        RoutingMode.GLOBAL to s.routingGlobal,
                                        RoutingMode.BYPASS_LAN to s.routingBypassLan,
                                        RoutingMode.BYPASS_IRAN to s.routingBypassIran,
                                    ),
                                    selected = cfg.routingMode,
                                    onSelect = { rm -> onUpdateSettings { it.copy(routingMode = rm) } },
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = s.routingModeDesc,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.5.sp,
                                    lineHeight = 18.sp,
                                )

                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(14.dp))

                                Text(
                                    s.dnsPresetLabel,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(8.dp))
                                SegmentedPicker(
                                    options = DnsPreset.entries.map { it to it.label },
                                    selected = cfg.dnsPreset,
                                    onSelect = { dp -> onUpdateSettings { it.copy(dnsPreset = dp) } },
                                )

                                Spacer(Modifier.height(14.dp))
                                SettingsToggleRow(
                                    title = s.autoFailoverTitle,
                                    subtitle = s.autoFailoverDesc,
                                    checked = cfg.autoFailover,
                                    onCheckedChange = { v -> onUpdateSettings { it.copy(autoFailover = v) } },
                                )

                                Spacer(Modifier.height(10.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(10.dp))

                                SettingsNavRow(
                                    title = s.splitTunnelTitle,
                                    subtitle = if (cfg.splitTunnelMode == SplitTunnelMode.ALLOW_ONLY) {
                                        s.splitTunnelAllowDesc(cfg.splitTunnelPackages.size)
                                    } else {
                                        s.splitTunnelDesc(cfg.splitTunnelPackages.size)
                                    },
                                    onClick = onOpenSplitTunnel,
                                ) {
                                    AppsIcon(color = c.accent, size = 18.dp)
                                }

                                Spacer(Modifier.height(8.dp))
                                SettingsNavRow(
                                    title = s.firefoxAccountTitle,
                                    subtitle = fxState.activeAccount?.email?.ifBlank { fxState.activeAccount?.name } ?: s.firefoxSectionDesc,
                                    badge = if (fxState.hasAccount) s.firefoxOnlineBadge else s.firefoxOfflineBadge,
                                    onClick = onOpenFirefox,
                                )
                            }
                        }

                        item {
                            SectionCard(title = s.advancedOptionsSection) {
                                SettingsToggleRow(
                                    title = s.disableQuicTitle,
                                    subtitle = s.disableQuicDesc,
                                    checked = cfg.blockQuic,
                                    onCheckedChange = { v -> onUpdateSettings { it.copy(blockQuic = v) } },
                                )
                                Spacer(Modifier.height(10.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(10.dp))
                                SettingsToggleRow(
                                    title = s.tlsFragmentTitle,
                                    subtitle = s.tlsFragmentDesc,
                                    checked = cfg.tlsFragment,
                                    onCheckedChange = { v -> onUpdateSettings { it.copy(tlsFragment = v) } },
                                )
                                Spacer(Modifier.height(10.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(10.dp))
                                SettingsToggleRow(
                                    title = s.localProxyTitle,
                                    subtitle = s.localProxyDesc,
                                    checked = cfg.enableLocalProxy,
                                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableLocalProxy = v) } },
                                )
                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(14.dp))

                                RulerSlider(
                                    label = s.vpnMtuLabel,
                                    value = cfg.vpnMtu,
                                    valueRange = 1280..1500,
                                    step = 20,
                                    formatValue = { "$it" },
                                    onValueChange = { mtu -> onUpdateSettings { it.copy(vpnMtu = mtu) } },
                                )
                                Spacer(Modifier.height(14.dp))
                                RulerSlider(
                                    label = s.idleDisconnectLabel,
                                    value = cfg.idleDisconnectMin,
                                    valueRange = 0..120,
                                    step = 10,
                                    formatValue = { if (it == 0) s.intervalOff else "${it}m" },
                                    onValueChange = { mins -> onUpdateSettings { it.copy(idleDisconnectMin = mins) } },
                                )

                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))

                                SettingsTextField(
                                    label = s.customDohLabel,
                                    value = cfg.customDohUrl,
                                    placeholder = s.customDohHint,
                                    onValueChange = { v -> onUpdateSettings { it.copy(customDohUrl = v) } },
                                )
                                Spacer(Modifier.height(12.dp))
                                SettingsTextField(
                                    label = s.bypassDomainsLabel,
                                    value = cfg.bypassDomains,
                                    placeholder = s.bypassDomainsHint,
                                    onValueChange = { v -> onUpdateSettings { it.copy(bypassDomains = v) } },
                                )
                            }
                        }

                        item {
                            SectionCard(title = if (isFa) "تنظیمات سیستم اندروید" else "Android System") {
                                SettingsNavRow(
                                    title = s.systemVpnTitle,
                                    subtitle = s.systemVpnDesc,
                                    onClick = onOpenSystemVpnSettings,
                                )
                                Spacer(Modifier.height(8.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(8.dp))
                                SettingsNavRow(
                                    title = s.batteryOptTitle,
                                    subtitle = s.batteryOptDesc,
                                    onClick = onOpenBatterySettings,
                                )
                            }
                        }
                    }

                    SettingsTab.SCANNER -> {
                        item {
                            SectionCard(title = s.scannerSection) {
                                RulerSlider(
                                    label = s.concurrencyLabel,
                                    value = cfg.concurrency,
                                    valueRange = 20..160,
                                    step = 10,
                                    formatValue = { "$it" },
                                    onValueChange = { v -> onUpdateSettings { it.copy(concurrency = v) } },
                                )
                                Spacer(Modifier.height(16.dp))
                                RulerSlider(
                                    label = s.timeoutLabel,
                                    value = cfg.timeoutSec,
                                    valueRange = 2..12,
                                    step = 1,
                                    formatValue = { "${it}s" },
                                    onValueChange = { v -> onUpdateSettings { it.copy(timeoutSec = v) } },
                                )
                                Spacer(Modifier.height(16.dp))
                                RulerSlider(
                                    label = s.intervalLabel,
                                    value = cfg.autoIntervalMin,
                                    valueRange = 0..60,
                                    step = 5,
                                    formatValue = { if (it == 0) s.intervalOff else "${it}m" },
                                    onValueChange = { v -> onUpdateSettings { it.copy(autoIntervalMin = v) } },
                                )
                            }
                        }

                        item {
                            SectionCard(title = s.securitySection) {
                                SettingsToggleRow(
                                    title = s.skipPrivateTitle,
                                    subtitle = s.skipPrivateDesc,
                                    checked = cfg.skipPrivateHosts,
                                    onCheckedChange = { v -> onUpdateSettings { it.copy(skipPrivateHosts = v) } },
                                )
                                Spacer(Modifier.height(12.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))
                                // Honest informational status: Xray v26+ enforces verified TLS (or explicit pcs/vcn pinning)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    ShieldCheckIcon(color = c.statusGreen, size = 18.dp)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = s.tlsStatusBadge,
                                            fontFamily = FontFamily.Monospace,
                                            color = c.statusGreen,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = s.allowInsecureDesc,
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkMuted,
                                            fontSize = 11.5.sp,
                                            lineHeight = 18.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalSubColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            fontFamily = VazirmatnFontFamily,
            color = c.inkSecondary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun <T> SegmentedPicker(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val c = LocalSubColors.current
    SlidingGlassSegmentedControl(
        options = options,
        selected = selected,
        onSelect = onSelect,
        modifier = Modifier.fillMaxWidth(),
        height = 40.dp,
        fontSize = 11.5.sp,
        accentActiveBorder = c.accent.copy(alpha = 0.45f),
    )
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = LocalSubColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = c.accentInk,
                checkedTrackColor = c.accent,
                uncheckedThumbColor = c.inkSecondary,
                uncheckedTrackColor = c.surfaceElevated,
                uncheckedBorderColor = c.hairline,
            ),
        )
    }
}

@Composable
private fun SettingsNavRow(
    title: String,
    subtitle: String,
    badge: String? = null,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
) {
    val c = LocalSubColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = title,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!badge.isNullOrBlank()) {
            AviationChip(text = badge, highlighted = false)
            Spacer(Modifier.width(8.dp))
        }
        ChevronEndIcon(color = c.inkMuted, size = 15.dp)
    }
}

@Composable
private fun SettingsTextField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
) {
    val c = LocalSubColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            fontFamily = VazirmatnFontFamily,
            color = c.inkSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.consoleBg)
                .padding(horizontal = 12.dp, vertical = 11.dp),
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = c.inkMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = c.inkPrimary,
                        fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun SettingsActionChip(
    text: String,
    onClick: () -> Unit,
    highlighted: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalSubColors.current
    Surface(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (highlighted) c.accent else c.surfaceElevated,
        border = if (highlighted) null else BorderStroke(1.dp, c.hairline),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text(
                text = text,
                fontFamily = VazirmatnFontFamily,
                color = if (highlighted) c.accentInk else c.inkPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SettingsActionRowButton(
    text: String,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
) {
    val c = LocalSubColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = c.surfaceElevated,
        border = BorderStroke(1.dp, c.hairline),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}