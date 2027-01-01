package app.subscanner.android.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.subscanner.android.BuildConfig
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.DelayTestMode
import app.subscanner.android.core.DelayTestType
import app.subscanner.android.core.DnsPreset
import app.subscanner.android.core.LogLevel
import app.subscanner.android.core.RoutingMode
import app.subscanner.android.core.ScanSettings
import app.subscanner.android.core.ScanUiState
import app.subscanner.android.core.ThemeMode
import app.subscanner.android.core.UpdateSource
import app.subscanner.android.core.UpdateUiState
import app.subscanner.android.ui.components.CopyIcon
import app.subscanner.android.ui.components.DownloadIcon
import app.subscanner.android.ui.components.MachinedCard
import app.subscanner.android.ui.components.MinimalEmptyState
import app.subscanner.android.ui.components.PrimaryPillButton
import app.subscanner.android.ui.components.RulerSlider
import app.subscanner.android.ui.components.ShieldCheckIcon
import app.subscanner.android.ui.components.SlidingGlassSegmentedControl
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily

@Composable
fun LogsScreen(
    state: ScanUiState,
    onCopyLogs: () -> Unit,
    onExportSanitizedLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val isFa = state.settings.language == AppLanguage.FA
    val listState = rememberLazyListState()
    val reducedMotion = LocalReducedMotion.current
    var previousLogCount by remember { mutableStateOf(0) }

    LaunchedEffect(state.logs.lastOrNull(), state.logs.size) {
        val count = state.logs.size
        val added = count - previousLogCount
        previousLogCount = count
        if (count == 0) return@LaunchedEffect
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        val nearBottom = lastVisible >= count - 4
        if (!nearBottom && added in 1..3) return@LaunchedEffect
        if (reducedMotion || added > 3 || lastVisible < 0) {
            listState.scrollToItem(count - 1)
        } else {
            listState.animateScrollToItem(count - 1)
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (onBack != null) {
                    MachinedCard(
                        modifier = Modifier
                            .size(38.dp)
                            .clickable(onClick = onBack),
                        cornerRadius = 12.dp,
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            app.subscanner.android.ui.components.ChevronStartIcon(
                                color = c.inkPrimary,
                                size = 16.dp,
                            )
                        }
                    }
                }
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
                itemsIndexed(
                    state.logs,
                    key = { index, entry -> "$index:${entry.timestamp}:${entry.message.hashCode()}" },
                ) { _, entry ->
                    val dotColor = when (entry.level) {
                        LogLevel.OK -> c.statusGreen
                        LogLevel.WARN -> c.signalAmber
                        LogLevel.ERR -> c.statusRed
                        LogLevel.INFO -> c.inkMuted.copy(alpha = 0.55f)
                    }
                    Row(
                        modifier = Modifier
                            .animateItem(fadeInSpec = tween(160), placementSpec = null, fadeOutSpec = tween(120))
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
                                    .clip(androidx.compose.foundation.shape.CircleShape)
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
    fxState: app.subscanner.android.firefox.FirefoxUiState,
    onOpenFirefox: () -> Unit,
    onUpdateSettings: ((ScanSettings) -> ScanSettings) -> Unit,
    onOpenSplitTunnel: () -> Unit,
    onOpenSystemVpnSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onCheckUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onDownloadFullUpdate: () -> Unit = {},
    onOpenReleasesPage: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    signerFingerprint: String,
    onCopyFingerprint: () -> Unit,
    showMigrationBanner: Boolean,
    onOpenLogs: () -> Unit = {},
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current
    val isFa = state.settings.language == AppLanguage.FA
    val cfg = state.settings
    var settingsTab by rememberSaveable(stateSaver = app.subscanner.android.ui.components.enumSaver(SettingsTab.GENERAL)) { mutableStateOf(SettingsTab.GENERAL) }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = s.settingsTitle,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                // Logs live here now (the bottom nav slot went to
                // Telegram): terminal icon at the header's end side —
                // top-left in RTL.
                MachinedCard(
                    modifier = Modifier
                        .size(38.dp)
                        .clickable(onClick = onOpenLogs),
                    cornerRadius = 12.dp,
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        app.subscanner.android.ui.components.TerminalIcon(
                            color = c.inkPrimary,
                            size = 17.dp,
                        )
                    }
                }
            }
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
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220, easing = FastOutSlowInEasing),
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
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    SegmentedPicker(
                                        options = DnsPreset.entries.map { it to it.label },
                                        selected = cfg.dnsPreset,
                                        onSelect = { dp -> onUpdateSettings { it.copy(dnsPreset = dp) } },
                                    )
                                }

                                Spacer(Modifier.height(12.dp))
                                SettingsTextField(
                                    label = s.customDohLabel,
                                    value = cfg.customDohUrl,
                                    hint = s.customDohHint,
                                    onValueChange = { v -> onUpdateSettings { it.copy(customDohUrl = v) } },
                                )

                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))

                                SettingToggleRow(
                                    title = s.autoFailoverTitle,
                                    subtitle = s.autoFailoverDesc,
                                    checked = cfg.autoFailover,
                                    onCheckedChange = { checked -> onUpdateSettings { it.copy(autoFailover = checked) } },
                                )
                                Spacer(Modifier.height(12.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(onClick = onOpenSplitTunnel)
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text(
                                            text = s.splitTunnelTitle,
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = if (cfg.splitTunnelMode == app.subscanner.android.core.SplitTunnelMode.ALLOW_ONLY) {
                                                s.splitTunnelAllowDesc(cfg.splitTunnelPackages.size)
                                            } else {
                                                s.splitTunnelDesc(cfg.splitTunnelPackages.size)
                                            },
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkMuted,
                                            fontSize = 12.sp,
                                        )
                                    }
                                    app.subscanner.android.ui.components.AppsIcon(color = c.signalAmber, size = 18.dp)
                                }
                                Spacer(Modifier.height(12.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(onClick = onOpenSystemVpnSettings)
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text(
                                            text = s.systemVpnTitle,
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = s.systemVpnDesc,
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkMuted,
                                            fontSize = 12.sp,
                                            lineHeight = 18.sp,
                                        )
                                    }
                                    ShieldCheckIcon(color = c.statusGreen, size = 18.dp)
                                }
                            }
                        }

                        // Firefox VPN card inside VPN tab
                        item {
                            SectionCard(title = s.engineFirefox) {
                                val acc = fxState.activeAccount
                                val fxConnected = acc != null && fxState.coreReady
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(onClick = onOpenFirefox)
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Surface(
                                        modifier = Modifier.size(42.dp),
                                        shape = app.subscanner.android.ui.components.ExpressiveCookieShape(lobes = 8, depth = 0.10f),
                                        color = if (fxConnected) c.statusGreen.copy(alpha = if (c.isDark) 0.18f else 0.14f) else c.accentContainer,
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = "Fx",
                                                color = if (fxConnected) c.statusGreen else c.accentOnContainer,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                                        ) {
                                            Text(
                                                text = if (acc != null) acc.email.ifBlank { acc.name } else s.firefox.loginBtn,
                                                fontFamily = if (acc != null) FontFamily.Monospace else VazirmatnFontFamily,
                                                color = c.inkPrimary,
                                                fontSize = if (acc != null) 13.sp else 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            if (acc != null && (acc.unlimited || acc.limitBytes <= 0L)) {
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = c.statusGreen.copy(alpha = if (c.isDark) 0.14f else 0.10f),
                                                ) {
                                                    Text(
                                                        text = s.firefox.unlimitedLabel,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                        fontFamily = VazirmatnFontFamily,
                                                        color = c.statusGreen,
                                                        fontSize = 9.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = if (acc != null && !acc.unlimited && acc.limitBytes > 0L) {
                                                val remGb = "%.1f GB".format(acc.remainingBytes / (1024f * 1024f * 1024f))
                                                "${s.firefox.quotaLeft(remGb)} · ${s.firefox.sectionDesc}"
                                            } else {
                                                s.firefox.sectionDesc
                                            },
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkMuted,
                                            fontSize = 11.5.sp,
                                            lineHeight = 17.sp,
                                        )
                                    }
                                    app.subscanner.android.ui.components.ChevronEndIcon(color = c.accent, size = 15.dp)
                                }
                                Spacer(Modifier.height(10.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = s.firefox.notice,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 10.5.sp,
                                    lineHeight = 16.sp,
                                )
                            }
                        }

                        // Advanced tunnel options card
                        item {
                            SectionCard(title = s.advancedOptionsSection) {
                                SettingToggleRow(
                                    title = s.disableQuicTitle,
                                    subtitle = s.disableQuicDesc,
                                    checked = cfg.blockQuic,
                                    onCheckedChange = { checked -> onUpdateSettings { it.copy(blockQuic = checked) } },
                                )
                                Spacer(Modifier.height(12.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))

                                SettingToggleRow(
                                    title = s.tlsFragmentTitle,
                                    subtitle = s.tlsFragmentDesc,
                                    checked = cfg.tlsFragment,
                                    onCheckedChange = { checked -> onUpdateSettings { it.copy(tlsFragment = checked) } },
                                )
                                Spacer(Modifier.height(12.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))

                                SettingToggleRow(
                                    title = s.localProxyTitle,
                                    subtitle = s.localProxyDesc,
                                    checked = cfg.enableLocalProxy,
                                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableLocalProxy = checked) } },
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
                                    onValueChange = { v -> onUpdateSettings { it.copy(vpnMtu = v) } },
                                )
                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))

                                Text(
                                    s.idleDisconnectLabel,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(8.dp))
                                SegmentedPicker(
                                    options = listOf(
                                        0 to s.intervalOff,
                                        15 to "15m",
                                        30 to "30m",
                                        60 to "60m",
                                    ),
                                    selected = cfg.idleDisconnectMin,
                                    onSelect = { m -> onUpdateSettings { it.copy(idleDisconnectMin = m) } },
                                )

                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    s.subUpdate.label,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(8.dp))
                                SegmentedPicker(
                                    options = listOf(
                                        app.subscanner.android.core.SubAutoUpdateInterval.EVERY_ENTRY to s.subUpdate.everyEntry,
                                        app.subscanner.android.core.SubAutoUpdateInterval.HOURLY to s.subUpdate.hourly,
                                        app.subscanner.android.core.SubAutoUpdateInterval.EVERY_3H to s.subUpdate.every3h,
                                    ),
                                    selected = cfg.subAutoUpdateInterval,
                                    onSelect = { m -> onUpdateSettings { it.copy(subAutoUpdateInterval = m) } },
                                )
                                Spacer(Modifier.height(6.dp))
                                SegmentedPicker(
                                    options = listOf(
                                        app.subscanner.android.core.SubAutoUpdateInterval.EVERY_6H to s.subUpdate.every6h,
                                        app.subscanner.android.core.SubAutoUpdateInterval.EVERY_12H to s.subUpdate.every12h,
                                        app.subscanner.android.core.SubAutoUpdateInterval.DAILY to s.subUpdate.daily,
                                    ),
                                    selected = cfg.subAutoUpdateInterval,
                                    onSelect = { m -> onUpdateSettings { it.copy(subAutoUpdateInterval = m) } },
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = s.subUpdate.desc,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.5.sp,
                                    lineHeight = 18.sp,
                                )

                                Spacer(Modifier.height(12.dp))
                                SettingsTextField(
                                    label = s.bypassDomainsLabel,
                                    value = cfg.bypassDomains,
                                    hint = s.bypassDomainsHint,
                                    onValueChange = { v -> onUpdateSettings { it.copy(bypassDomains = v) } },
                                )

                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(onClick = onOpenBatterySettings)
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text(
                                            text = s.batteryOptTitle,
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = s.batteryOptDesc,
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkMuted,
                                            fontSize = 12.sp,
                                            lineHeight = 18.sp,
                                        )
                                    }
                                    app.subscanner.android.ui.components.ChevronEndIcon(color = c.inkMuted, size = 15.dp)
                                }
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
                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(14.dp))

                                RulerSlider(
                                    label = s.timeoutLabel,
                                    value = cfg.timeoutSec,
                                    valueRange = 2..12,
                                    step = 1,
                                    formatValue = { "${it}s" },
                                    onValueChange = { v -> onUpdateSettings { it.copy(timeoutSec = v) } },
                                )
                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(14.dp))

                                RulerSlider(
                                    label = s.intervalLabel,
                                    value = cfg.autoIntervalMin,
                                    valueRange = 0..60,
                                    step = 5,
                                    formatValue = { if (it == 0) s.intervalOff else "${it}m" },
                                    onValueChange = { v -> onUpdateSettings { it.copy(autoIntervalMin = v) } },
                                )
                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(14.dp))

                                Text(
                                    s.delayModeLabel,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(8.dp))
                                SegmentedPicker(
                                    options = listOf(
                                        DelayTestMode.WARM to s.delayModeWarm,
                                        DelayTestMode.COLD to s.delayModeCold,
                                    ),
                                    selected = cfg.delayTestMode,
                                    onSelect = { m -> onUpdateSettings { it.copy(delayTestMode = m) } },
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = s.delayModeDesc,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.5.sp,
                                    lineHeight = 18.sp,
                                )
                                Spacer(Modifier.height(14.dp))

                                Text(
                                    s.delayTypeLabel,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(8.dp))
                                SegmentedPicker(
                                    options = listOf(
                                        DelayTestType.HTTPS to s.delayTypeHttps,
                                        DelayTestType.TCP to s.delayTypeTcp,
                                    ),
                                    selected = cfg.delayTestType,
                                    onSelect = { m -> onUpdateSettings { it.copy(delayTestType = m) } },
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = s.delayTypeDesc,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.5.sp,
                                    lineHeight = 18.sp,
                                )
                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                Spacer(Modifier.height(14.dp))

                                RulerSlider(
                                    label = s.batchConcurrencyLabel,
                                    value = cfg.batchTestConcurrency,
                                    valueRange = 1..32,
                                    step = 1,
                                    formatValue = { "$it" },
                                    onValueChange = { v -> onUpdateSettings { it.copy(batchTestConcurrency = v) } },
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = s.batchConcurrencyDesc,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.5.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                        }

                        item {
                            SectionCard(title = s.securitySection) {
                                SettingToggleRow(
                                    title = s.skipPrivateTitle,
                                    subtitle = s.skipPrivateDesc,
                                    checked = cfg.skipPrivateHosts,
                                    onCheckedChange = { checked -> onUpdateSettings { it.copy(skipPrivateHosts = checked) } },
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

                    SettingsTab.GENERAL -> {
                        item {
                            SectionCard(title = s.appearanceSection) {
                                Text(
                                    s.themeLabel,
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
                                    onSelect = { m -> onUpdateSettings { it.copy(themeMode = m) } },
                                )

                                Spacer(Modifier.height(16.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        s.accentLabel,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        s.accentPresetName(cfg.accentPreset),
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.accent,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                AccentColorSwatchRow(
                                    selected = cfg.accentPreset,
                                    isDark = c.isDark,
                                    onSelect = { preset -> onUpdateSettings { it.copy(accentPreset = preset) } },
                                )

                                Spacer(Modifier.height(16.dp))
                                Text(
                                    s.languageLabel,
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
                                    onSelect = { l -> onUpdateSettings { it.copy(language = l) } },
                                )
                            }
                        }

                        item {
                            SectionCard(title = s.updatesSection) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = s.currentVersionLabel(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                                                fontFamily = VazirmatnFontFamily,
                                                color = c.inkPrimary,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = s.updateSourceNote,
                                                fontFamily = VazirmatnFontFamily,
                                                color = c.inkMuted,
                                                fontSize = 11.5.sp,
                                                lineHeight = 17.sp,
                                            )
                                        }
                                    }

                                    val checkBusy = updateState is UpdateUiState.Checking ||
                                        updateState is UpdateUiState.Downloading ||
                                        updateState is UpdateUiState.Verifying
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(44.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable(enabled = !checkBusy, onClick = onCheckUpdate),
                                        shape = RoundedCornerShape(12.dp),
                                        color = c.surfaceElevated,
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center,
                                        ) {
                                            DownloadIcon(color = if (checkBusy) c.inkMuted else c.accent, size = 16.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = when {
                                                    updateState is UpdateUiState.Checking &&
                                                        updateState.source == UpdateSource.DRIVE -> s.checkingUpdateDrive
                                                    updateState is UpdateUiState.Checking -> s.checkingUpdate
                                                    else -> s.checkUpdate
                                                },
                                                fontFamily = VazirmatnFontFamily,
                                                color = if (checkBusy) c.inkMuted else c.inkPrimary,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }

                                    when (updateState) {
                                        UpdateUiState.Idle -> Unit
                                        is UpdateUiState.Checking -> {
                                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                                app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator(
                                                    color = c.accent,
                                                    trackColor = c.surfaceElevated,
                                                    strokeWidth = 3.8.dp,
                                                    wavelength = 26.dp,
                                                    amplitude = 2.8.dp,
                                                )
                                            }
                                        }
                                        is UpdateUiState.UpToDate -> {
                                            Text(
                                                text = s.upToDate(updateState.versionName) + " · " +
                                                    if (updateState.source == UpdateSource.DRIVE) {
                                                        s.updateSourceDrive
                                                    } else {
                                                        s.updateSourceGitHub
                                                    },
                                                fontFamily = VazirmatnFontFamily,
                                                color = c.statusGreen,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                        is UpdateUiState.Available -> {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(c.consoleBg)
                                                    .padding(12.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = s.updateAvailable(updateState.manifest.versionName),
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.accent,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                                Text(
                                                    text = if (updateState.source == UpdateSource.DRIVE) {
                                                        s.updateSourceDrive
                                                    } else {
                                                        s.updateSourceGitHub
                                                    },
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.inkMuted,
                                                    fontSize = 11.5.sp,
                                                )
                                                if (updateState.manifest.releaseNotes.isNotEmpty()) {
                                                    Text(
                                                        text = updateState.manifest.releaseNotes,
                                                        fontFamily = VazirmatnFontFamily,
                                                        color = c.inkSecondary,
                                                        fontSize = 12.sp,
                                                        lineHeight = 18.sp,
                                                    )
                                                }
                                                val fullMb = if (updateState.artifact.sizeBytes > 0) {
                                                    "%.1f MB".format(updateState.artifact.sizeBytes / (1024f * 1024f))
                                                } else ""
                                                val sizeLabel = if (updateState.delta != null && updateState.delta.sizeBytes > 0) {
                                                    val dMb = "%.2f MB".format(updateState.delta.sizeBytes / (1024f * 1024f))
                                                    "${updateState.abi} · Δ $dMb / $fullMb"
                                                } else {
                                                    listOf(updateState.abi, fullMb).filter { it.isNotEmpty() }.joinToString(" · ")
                                                }
                                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                                    Text(
                                                        text = sizeLabel,
                                                        color = if (updateState.delta != null) c.statusGreen else c.inkMuted,
                                                        fontSize = 11.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                    )
                                                }
                                                PrimaryPillButton(
                                                    text = s.installNewVersion,
                                                    onClick = onInstallUpdate,
                                                    containerColor = c.accent,
                                                    contentColor = c.accentInk,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                        }
                                        is UpdateUiState.Downloading -> {
                                            val pct = (updateState.progress * 100).toInt().coerceIn(0, 100)
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(
                                                    text = (if (updateState.isDelta) {
                                                        "${s.downloadingUpdate(pct)} (Δ)"
                                                    } else {
                                                        s.downloadingUpdate(pct)
                                                    }) + " · " + if (updateState.source == UpdateSource.DRIVE) {
                                                        s.updateSourceDrive
                                                    } else {
                                                        s.updateSourceGitHub
                                                    },
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.inkPrimary,
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                                    app.subscanner.android.ui.components.WavyLinearProgressIndicator(
                                                        progress = updateState.progress,
                                                        color = c.accent,
                                                        trackColor = c.surfaceElevated,
                                                        strokeWidth = 4.2.dp,
                                                        wavelength = 26.dp,
                                                        amplitude = 3.0.dp,
                                                        animated = !reducedMotion,
                                                    )
                                                }
                                                if (updateState.totalBytes > 0) {
                                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                                        Text(
                                                            text = "%.2f / %.2f MB".format(
                                                                updateState.bytesRead / (1024f * 1024f),
                                                                updateState.totalBytes / (1024f * 1024f),
                                                            ),
                                                            color = c.inkMuted,
                                                            fontSize = 10.5.sp,
                                                            fontFamily = FontFamily.Monospace,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        is UpdateUiState.Verifying -> {
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(
                                                    text = s.verifyingUpdate,
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.accent,
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                                    app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator(
                                                        color = c.statusGreen,
                                                        trackColor = c.surfaceElevated,
                                                        strokeWidth = 3.8.dp,
                                                        wavelength = 26.dp,
                                                        amplitude = 2.8.dp,
                                                    )
                                                }
                                            }
                                        }
                                        is UpdateUiState.ReadyToInstall -> {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(
                                                    text = if (updateState.needsUnknownSources) s.allowUnknownSourcesHint else s.updateReadyHint,
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = if (updateState.needsUnknownSources) c.signalAmber else c.statusGreen,
                                                    fontSize = 12.sp,
                                                    lineHeight = 18.sp,
                                                )
                                                PrimaryPillButton(
                                                    text = s.installNewVersion,
                                                    onClick = onInstallUpdate,
                                                    containerColor = c.accent,
                                                    contentColor = c.accentInk,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                        }
                                        is UpdateUiState.DeltaFailed -> {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(
                                                    text = s.deltaUpdate.failedTitle,
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.statusRed,
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    lineHeight = 18.sp,
                                                )
                                                Text(
                                                    text = s.deltaUpdate.failedReason(updateState.reason),
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.inkSecondary,
                                                    fontSize = 12.sp,
                                                    lineHeight = 18.sp,
                                                )
                                                Text(
                                                    text = s.deltaUpdate.fullNotStarted,
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.inkMuted,
                                                    fontSize = 11.5.sp,
                                                    lineHeight = 17.sp,
                                                )
                                                PrimaryPillButton(
                                                    text = s.deltaUpdate.retryDelta,
                                                    onClick = onInstallUpdate,
                                                    containerColor = c.accent,
                                                    contentColor = c.accentInk,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                                val fullMb = "%.1f MB".format(
                                                    updateState.artifact.sizeBytes / (1024f * 1024f),
                                                )
                                                PrimaryPillButton(
                                                    text = s.deltaUpdate.downloadFull(fullMb),
                                                    onClick = onDownloadFullUpdate,
                                                    containerColor = c.surfaceElevated,
                                                    contentColor = c.inkPrimary,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                        }
                                        is UpdateUiState.Failed -> {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(
                                                    text = s.updateFailed(updateState.message),
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.statusRed,
                                                    fontSize = 12.sp,
                                                    lineHeight = 18.sp,
                                                )
                                                if (updateState.manifest != null && updateState.artifact != null) {
                                                    PrimaryPillButton(
                                                        text = s.installNewVersion,
                                                        onClick = onInstallUpdate,
                                                        containerColor = c.accent,
                                                        contentColor = c.accentInk,
                                                        modifier = Modifier.fillMaxWidth(),
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Text(
                                        text = s.openReleasesPage,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.accent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable(onClick = onOpenReleasesPage)
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }

                        // Encrypted Backup & Restore (AES-256-GCM + PBKDF2)
                        item {
                            SectionCard(title = if (isFa) "بکاپ رمزدار و بازیابی" else "Encrypted Backup & Restore") {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(
                                        text = if (isFa) {
                                            "تمام پین‌شده‌ها، ساب‌های خصوصی، فایل‌های واردشده، تنظیمات و اسپلیت‌تانل در یک فایل رمزدار (AES-256-GCM) ذخیره می‌شوند."
                                        } else {
                                            "Exports pinned nodes, private subs, local imports, settings, and split-tunnel rules in a password-encrypted file (AES-256-GCM)."
                                        },
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkMuted,
                                        fontSize = 11.5.sp,
                                        lineHeight = 18.sp,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        PrimaryPillButton(
                                            text = if (isFa) "گرفتن بکاپ" else "Export backup",
                                            onClick = onExportBackup,
                                            containerColor = c.accent,
                                            contentColor = c.accentInk,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(46.dp)
                                                .clip(RoundedCornerShape(99.dp))
                                                .clickable(onClick = onImportBackup),
                                            shape = RoundedCornerShape(99.dp),
                                            color = c.surfaceElevated,
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = if (isFa) "بازگردانی بکاپ" else "Restore backup",
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.inkPrimary,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // About & Signer Fingerprint + Migration Notice
                        item {
                            SectionCard(title = if (isFa) "درباره" else "About") {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (showMigrationBanner) {
                                        Surface(
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(12.dp),
                                            color = c.signalAmber.copy(alpha = if (c.isDark) 0.14f else 0.12f),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, c.signalAmber.copy(alpha = 0.45f)),
                                        ) {
                                            Text(
                                                text = if (isFa) {
                                                    "نسخه بعدی امضای رسمی دارد؛ اول بکاپ بگیر، بعد نسخه جدید را نصب و بکاپ را برگردان."
                                                } else {
                                                    "The next release uses the official signing key. Take a backup first, then install the new version and restore your backup."
                                                },
                                                modifier = Modifier.padding(12.dp),
                                                fontFamily = VazirmatnFontFamily,
                                                color = c.signalAmber,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                lineHeight = 19.sp,
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = if (isFa) "نسخه برنامه" else "App version",
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.inkSecondary,
                                            fontSize = 12.5.sp,
                                        )
                                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                            Text(
                                                text = "v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})",
                                                fontFamily = FontFamily.Monospace,
                                                color = c.inkPrimary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(c.consoleBg)
                                            .clickable(onClick = onCopyFingerprint)
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = if (isFa) "فینگرپرینت امضاکننده (SHA-256)" else "Signer fingerprint (SHA-256)",
                                                fontFamily = VazirmatnFontFamily,
                                                color = c.inkSecondary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            CopyIcon(color = c.inkMuted, size = 13.dp)
                                        }
                                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                            Text(
                                                text = signerFingerprint,
                                                fontFamily = FontFamily.Monospace,
                                                color = c.inkPrimary,
                                                fontSize = 10.sp,
                                                lineHeight = 14.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = s.aboutCore,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.5.sp,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = state.xrayVersion,
                                    style = TextStyle(color = c.inkMuted.copy(alpha = 0.7f), fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    val c = LocalSubColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            fontFamily = VazirmatnFontFamily,
            color = c.inkSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
            Column(modifier = Modifier.padding(16.dp)) {
                content()
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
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
            Text(title, fontFamily = VazirmatnFontFamily, color = c.inkPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, fontFamily = VazirmatnFontFamily, color = c.inkMuted, fontSize = 12.sp, lineHeight = 19.sp)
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
        height = 42.dp,
        fontSize = 11.5.sp,
        useLiveBackdrop = false,
        accentActiveBorder = c.accent.copy(alpha = 0.55f),
    )
}

@Composable
private fun SettingsTextField(
    label: String,
    value: String,
    hint: String,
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
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.consoleBg)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = hint,
                        color = c.inkMuted,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                androidx.compose.foundation.text.BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = c.inkPrimary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun AccentColorSwatchRow(
    selected: app.subscanner.android.core.AccentPreset,
    isDark: Boolean,
    onSelect: (app.subscanner.android.core.AccentPreset) -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val cookieShape = remember { app.subscanner.android.ui.components.ExpressiveCookieShape(lobes = 8, depth = 0.11f) }

    androidx.compose.foundation.lazy.LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(app.subscanner.android.core.AccentPreset.entries, key = { it.name }) { preset ->
            val scheme = remember(preset, isDark, context) {
                app.subscanner.android.ui.theme.resolveAccentColorScheme(preset, isDark, context)
            }
            val isSelected = preset == selected
            val swatchSize by animateDpAsState(
                targetValue = if (isSelected) 34.dp else 36.dp,
                animationSpec = spring(dampingRatio = 0.8f, stiffness = 420f),
                label = "accentSwatchSize",
            )
            val labelColor by animateColorAsState(
                targetValue = if (isSelected) c.inkPrimary else c.inkMuted,
                animationSpec = tween(200, easing = FastOutSlowInEasing),
                label = "accentLabelColor",
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelect(preset) }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Box(
                    modifier = Modifier.size(44.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isSelected,
                        enter = fadeIn(tween(200)),
                        exit = fadeOut(tween(160)),
                    ) {
                        Surface(
                            modifier = Modifier.size(44.dp),
                            shape = cookieShape,
                            color = Color.Transparent,
                            border = androidx.compose.foundation.BorderStroke(2.dp, scheme.primary),
                        ) {}
                    }
                    Surface(
                        modifier = Modifier.size(swatchSize),
                        shape = cookieShape,
                        color = scheme.primary,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (preset == app.subscanner.android.core.AccentPreset.MATERIAL_YOU && !isSelected) {
                                androidx.compose.foundation.Canvas(modifier = Modifier.size(16.dp)) {
                                    val r = size.minDimension * 0.24f
                                    drawCircle(scheme.onPrimary.copy(alpha = 0.90f), r, androidx.compose.ui.geometry.Offset(size.width * 0.30f, size.height * 0.30f))
                                    drawCircle(scheme.primaryContainer, r, androidx.compose.ui.geometry.Offset(size.width * 0.70f, size.height * 0.30f))
                                    drawCircle(scheme.secondaryContainer, r, androidx.compose.ui.geometry.Offset(size.width * 0.30f, size.height * 0.70f))
                                    drawCircle(scheme.onPrimary.copy(alpha = 0.65f), r, androidx.compose.ui.geometry.Offset(size.width * 0.70f, size.height * 0.70f))
                                }
                            } else if (isSelected) {
                                app.subscanner.android.ui.components.CheckIcon(
                                    color = scheme.onPrimary,
                                    size = 16.dp,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = s.accentPresetName(preset),
                    fontFamily = VazirmatnFontFamily,
                    color = labelColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}
