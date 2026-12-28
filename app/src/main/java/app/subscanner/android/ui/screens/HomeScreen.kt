package app.subscanner.android.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.subscanner.android.core.CountryGroup
import app.subscanner.android.core.RoutingMode
import app.subscanner.android.core.ScanUiState
import app.subscanner.android.core.SubParser
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.core.VpnUiState
import app.subscanner.android.ui.components.AviationChip
import app.subscanner.android.ui.components.ChevronEndIcon
import app.subscanner.android.ui.components.CopyIcon
import app.subscanner.android.ui.components.LatencyDistributionStrip
import app.subscanner.android.ui.components.MachinedCard
import app.subscanner.android.ui.components.MinimalEmptyState
import app.subscanner.android.ui.components.NextNodeIcon
import app.subscanner.android.ui.components.PowerIcon
import app.subscanner.android.ui.components.PrimaryPillButton
import app.subscanner.android.ui.components.PulseIcon
import app.subscanner.android.ui.components.ReticleIcon
import app.subscanner.android.ui.components.SignalBars
import app.subscanner.android.ui.components.TelemetryHorizonGauge
import app.subscanner.android.ui.components.countryFlagEmoji
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class HomeMode { VPN, SCANNER }

@Composable
fun HomeScreen(
    state: ScanUiState,
    vpnState: VpnUiState,
    fxState: app.subscanner.android.firefox.FirefoxUiState,
    onSwitchEngine: (app.subscanner.android.core.VpnEngine) -> Unit,
    onOpenFirefoxSheet: (FirefoxSheetTab) -> Unit,
    onToggleScan: () -> Unit,
    onToggleVpn: () -> Unit,
    onRetestPing: () -> Unit,
    onNextNode: () -> Unit,
    onAutoBest: () -> Unit,
    onCancelAutoBest: () -> Unit,
    onSpeedTest: () -> Unit,
    onReloadVpn: () -> Unit,
    onUpdateSettings: ((app.subscanner.android.core.ScanSettings) -> app.subscanner.android.core.ScanSettings) -> Unit,
    onOpenSplitTunnel: () -> Unit,
    onCopyExitIp: (String) -> Unit,
    onExportAll: () -> Unit,
    onShareAll: () -> Unit,
    onClearAll: () -> Unit,
    onOpenCountries: () -> Unit,
    onSelectCountry: (CountryGroup) -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current
    val opticalBg = app.subscanner.android.ui.components.LocalOpticalBgBackdrop.current
    var mode by rememberSaveable { mutableStateOf(HomeMode.VPN) }

    val isConnected = vpnState.status == VpnStatus.CONNECTED
    val isBusy = vpnState.status == VpnStatus.CONNECTING || vpnState.status == VpnStatus.RECONNECTING
    val statusDotColor by animateColorAsState(
        targetValue = when (vpnState.status) {
            VpnStatus.CONNECTED -> c.statusGreen
            VpnStatus.CONNECTING, VpnStatus.RECONNECTING -> c.signalAmber
            VpnStatus.ERROR -> c.statusRed
            VpnStatus.DISCONNECTED -> c.inkMuted
        },
        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
        label = "statusDotColor",
    )
    val statusBadgeBg by animateColorAsState(
        targetValue = when {
            isConnected -> c.statusGreen.copy(alpha = if (c.isDark) 0.14f else 0.10f)
            isBusy -> c.signalAmber.copy(alpha = if (c.isDark) 0.14f else 0.10f)
            else -> c.surface
        },
        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
        label = "statusBadgeBg",
    )
    val statusBadgeBorder by animateColorAsState(
        targetValue = when {
            isConnected -> c.statusGreen.copy(alpha = 0.42f)
            isBusy -> c.signalAmber.copy(alpha = 0.42f)
            else -> c.hairline
        },
        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
        label = "statusBadgeBorder",
    )
    val statusBadgeText = when (vpnState.status) {
        VpnStatus.CONNECTED -> s.protectedLabel
        VpnStatus.CONNECTING -> s.connectingVpn
        VpnStatus.RECONNECTING -> s.reconnectingVpn
        VpnStatus.ERROR -> "ERROR"
        VpnStatus.DISCONNECTED -> s.offlineLabel
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        // Clean Inspora-style top bar: bare status dot + label, quiet sliding capsule toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                shape = RoundedCornerShape(99.dp),
                color = statusBadgeBg,
                border = BorderStroke(1.dp, statusBadgeBorder),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    // Fixed slot + phase-preserving morph speed: the badge
                    // width no longer jumps 11dp <-> 7dp on status change.
                    Box(modifier = Modifier.size(11.dp), contentAlignment = Alignment.Center) {
                        if (isConnected || isBusy) {
                            app.subscanner.android.ui.components.MorphingExpressiveBadge(
                                size = 11.dp,
                                fillColor = statusDotColor,
                                animate = !reducedMotion,
                                cycleDurationMs = if (isBusy) 2200 else 5000,
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor),
                            )
                        }
                    }
                    Text(
                        text = statusBadgeText,
                        fontFamily = VazirmatnFontFamily,
                        color = if (isConnected) c.statusGreen else if (isBusy) c.signalAmber else c.inkSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }

            app.subscanner.android.ui.components.SlidingGlassSegmentedControl(
                options = listOf(
                    HomeMode.VPN to s.modeVpn,
                    HomeMode.SCANNER to s.modeScanner,
                ),
                selected = mode,
                onSelect = { mode = it },
                modifier = Modifier.width(148.dp),
                height = 36.dp,
                fontSize = 11.5.sp,
                pulseIndex = if (state.isRunning) 1 else -1,
            )
        }

        Crossfade(
            targetState = mode,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 230, easing = FastOutSlowInEasing),
            modifier = Modifier.fillMaxSize(),
            label = "homeModeFade",
        ) { currentMode ->
            when (currentMode) {
                HomeMode.VPN -> VpnCockpitView(
                    state = state,
                    vpnState = vpnState,
                    fxState = fxState,
                    onSwitchEngine = onSwitchEngine,
                    onOpenFirefoxSheet = onOpenFirefoxSheet,
                    onToggleVpn = onToggleVpn,
                    onRetestPing = onRetestPing,
                    onNextNode = onNextNode,
                    onAutoBest = onAutoBest,
                    onCancelAutoBest = onCancelAutoBest,
                    onSpeedTest = onSpeedTest,
                    onCopyExitIp = onCopyExitIp,
                    onOpenCountries = onOpenCountries,
                    onUpdateSettings = onUpdateSettings,
                    onSwitchToScanner = { mode = HomeMode.SCANNER },
                )
                HomeMode.SCANNER -> ScannerCockpitView(
                    state = state,
                    onToggleScan = onToggleScan,
                    onExportAll = onExportAll,
                    onShareAll = onShareAll,
                    onClearAll = onClearAll,
                    onOpenCountries = onOpenCountries,
                    onSelectCountry = onSelectCountry,
                )
            }
        }
    }
}

@Composable
private fun VpnCockpitView(
    state: ScanUiState,
    vpnState: VpnUiState,
    fxState: app.subscanner.android.firefox.FirefoxUiState,
    onSwitchEngine: (app.subscanner.android.core.VpnEngine) -> Unit,
    onOpenFirefoxSheet: (FirefoxSheetTab) -> Unit,
    onToggleVpn: () -> Unit,
    onRetestPing: () -> Unit,
    onNextNode: () -> Unit,
    onAutoBest: () -> Unit,
    onCancelAutoBest: () -> Unit,
    onSpeedTest: () -> Unit,
    onCopyExitIp: (String) -> Unit,
    onOpenCountries: () -> Unit,
    onUpdateSettings: ((app.subscanner.android.core.ScanSettings) -> app.subscanner.android.core.ScanSettings) -> Unit,
    onSwitchToScanner: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current
    val opticalBg = app.subscanner.android.ui.components.LocalOpticalBgBackdrop.current


    val isFirefox = state.settings.vpnEngine == app.subscanner.android.core.VpnEngine.FIREFOX
    val freeMode = app.subscanner.android.core.FreeEngineMode.fromEngine(state.settings.vpnEngine)
    val isConnected = vpnState.status == VpnStatus.CONNECTED
    val isBusy = vpnState.status == VpnStatus.CONNECTING || vpnState.status == VpnStatus.RECONNECTING
    val isError = vpnState.status == VpnStatus.ERROR
    val canConnect = if (isFirefox || freeMode != null) {
        // Firefox tap opens login if no account; free engines need nothing.
        true
    } else {
        isConnected || isBusy || state.countries.isNotEmpty() || state.pinnedNodes.isNotEmpty()
    }

    // Sub/txt configs compete here too, merged by country like the rest.
    val fastestScanned = remember(state) {
        state.mergedCountries().flatMap { it.items }.minByOrNull { it.rankMs }
    }
    val previewNode = vpnState.activeNode
        ?: fastestScanned
        ?: state.pinnedNodes.firstOrNull()?.toVerifiedNode()

    val cfg = state.settings
    val routeShort = when (cfg.routingMode) {
        RoutingMode.GLOBAL -> "ALL"
        RoutingMode.BYPASS_LAN -> "LAN"
        RoutingMode.BYPASS_IRAN -> ".IR"
    }

    var elapsedSec by remember(vpnState.connectedSinceMs, isConnected) {
        mutableLongStateOf(
            if (isConnected && vpnState.connectedSinceMs > 0L) {
                (System.currentTimeMillis() - vpnState.connectedSinceMs).coerceAtLeast(0L) / 1000L
            } else 0L,
        )
    }
    LaunchedEffect(isConnected, vpnState.connectedSinceMs) {
        if (isConnected && vpnState.connectedSinceMs > 0L) {
            while (true) {
                elapsedSec = (System.currentTimeMillis() - vpnState.connectedSinceMs).coerceAtLeast(0L) / 1000L
                delay(1000L)
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Clean centered Power Control hero with live AGSL Liquid Glass lens housing
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                app.subscanner.android.ui.components.SlidingGlassSegmentedControl(
                    options = listOf(
                        app.subscanner.android.core.VpnEngine.XRAY to s.engineXray,
                        app.subscanner.android.core.VpnEngine.FIREFOX to s.engineFirefox,
                    ),
                    selected = cfg.vpnEngine,
                    onSelect = onSwitchEngine,
                    modifier = Modifier.width(204.dp),
                    height = 38.dp,
                    fontSize = 11.5.sp,
                    useLiveBackdrop = true,
                    accentActiveBorder = (if (isFirefox) c.signalAmber else c.accent).copy(alpha = 0.55f),
                )

                Spacer(Modifier.height(8.dp))

                // Free, no-config engines (WARP / Psiphon / Tor via Aether).
                app.subscanner.android.ui.components.SlidingGlassSegmentedControl(
                    options = listOf(
                        app.subscanner.android.core.VpnEngine.WARP to s.engineWarp,
                        app.subscanner.android.core.VpnEngine.PSIPHON to s.enginePsiphon,
                        app.subscanner.android.core.VpnEngine.TOR to s.engineTor,
                    ),
                    selected = cfg.vpnEngine,
                    onSelect = onSwitchEngine,
                    modifier = Modifier.width(272.dp),
                    height = 38.dp,
                    fontSize = 11.5.sp,
                    useLiveBackdrop = true,
                    accentActiveBorder = c.statusGreen.copy(alpha = 0.55f),
                )

                if (freeMode != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = s.freeEnginesHint,
                        color = c.inkMuted,
                        fontSize = 11.sp,
                        fontFamily = VazirmatnFontFamily,
                    )
                }

                if (freeMode == app.subscanner.android.core.FreeEngineMode.TOR) {
                    Spacer(Modifier.height(8.dp))
                    app.subscanner.android.ui.components.SlidingGlassSegmentedControl(
                        options = listOf(
                            app.subscanner.android.core.TorTransport.AUTO to s.torTransportAuto,
                            app.subscanner.android.core.TorTransport.OBFS4 to "obfs4",
                            app.subscanner.android.core.TorTransport.WEBTUNNEL to "WebTunnel",
                            app.subscanner.android.core.TorTransport.SNOWFLAKE to "Snowflake",
                            app.subscanner.android.core.TorTransport.DIRECT to s.torTransportDirect,
                        ),
                        selected = cfg.torTransport,
                        onSelect = { transport ->
                            onUpdateSettings { it.copy(torTransport = transport) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        height = 34.dp,
                        fontSize = 10.5.sp,
                        useLiveBackdrop = true,
                    )
                }

                Spacer(Modifier.height(10.dp))

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    val tags = buildList {
                        if (isFirefox) add("MASQUE")
                        if (freeMode != null) add(freeMode.protocol.uppercase())
                        add(routeShort)
                        add(if (cfg.customDohUrl.isNotBlank()) "DoH" else cfg.dnsPreset.label)
                        add("MTU ${cfg.vpnMtu}")
                        if (cfg.blockQuic) add("noQUIC")
                        if (cfg.tlsFragment && !isFirefox && freeMode == null) add("FRAG")
                    }.joinToString("  ·  ")
                    Text(
                        text = tags,
                        color = c.inkMuted,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    )
                }

                Spacer(Modifier.height(10.dp))

                PowerReticleButton(
                    status = vpnState.status,
                    enabled = canConnect,
                    reducedMotion = reducedMotion,
                    onClick = onToggleVpn,
                )

                Spacer(Modifier.height(4.dp))

                if (isConnected) {
                    val fullTime = formatSessionDuration(elapsedSec)
                    val hhmm = fullTime.substringBeforeLast(':')
                    val ss = ":${fullTime.substringAfterLast(':')}"
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = hhmm,
                                style = TextStyle(
                                    color = c.inkPrimary,
                                    fontSize = 40.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum",
                                    letterSpacing = (-1.2).sp,
                                ),
                            )
                            Text(
                                text = ss,
                                style = TextStyle(
                                    color = c.inkMuted,
                                    fontSize = 40.sp,
                                    fontWeight = FontWeight.Normal,
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum",
                                    letterSpacing = (-1.2).sp,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    val ipToShow = previewNode?.exitIp?.ifBlank { previewNode.details.host }.orEmpty()
                    if (ipToShow.isNotEmpty()) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(c.statusGreen.copy(alpha = if (c.isDark) 0.12f else 0.08f))
                                    .clickable { onCopyExitIp(ipToShow) }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(c.statusGreen),
                                )
                                Text(
                                    text = ipToShow,
                                    color = c.inkPrimary,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium,
                                )
                                CopyIcon(color = c.inkMuted, size = 12.dp)
                            }
                        }
                    }
                } else {
                    Text(
                        text = when {
                            isBusy -> if (vpnState.status == VpnStatus.RECONNECTING) s.reconnectingVpn else s.connectingVpn
                            isError -> vpnState.errorMessage.ifBlank { "Error" }
                            canConnect -> s.connectVpn
                            else -> s.noNodeToConnect
                        },
                        fontFamily = VazirmatnFontFamily,
                        color = when {
                            isError -> c.statusRed
                            isBusy -> c.signalAmber
                            else -> c.inkPrimary
                        },
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isBusy) {
                        Spacer(Modifier.height(10.dp))
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator(
                                color = c.signalAmber,
                                trackColor = c.surfaceElevated,
                                strokeWidth = 3.6.dp,
                                wavelength = 24.dp,
                                amplitude = 2.6.dp,
                                modifier = Modifier.width(148.dp),
                            )
                        }
                    } else {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = if (canConnect) s.vpnStandbyHint else s.emptyCountriesSubtitle,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkMuted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 2. Classic VPN Server Location Selector Card
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = s.serverSelectorLabel,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkMuted,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                val fxAcc = fxState.activeAccount
                MachinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = freeMode == null) {
                            if (isFirefox) {
                                onOpenFirefoxSheet(if (fxState.hasAccount) FirefoxSheetTab.SERVERS else FirefoxSheetTab.ACCOUNTS)
                            } else {
                                onOpenCountries()
                            }
                        },
                    cornerRadius = 20.dp,
                    backgroundColor = c.surface,
                    borderColor = when {
                        isConnected -> c.statusGreen.copy(alpha = 0.44f)
                        isBusy -> c.signalAmber.copy(alpha = 0.36f)
                        else -> Color.Transparent
                    },
                    borderWidth = if (isConnected || isBusy) 1.dp else 0.dp,
                    useLiveBackdrop = true,
                    refractDp = 9.dp,
                    bezelDp = 18.dp,
                    dispersion = 0.08f,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val badgeCode = if (freeMode != null) {
                            when (freeMode) {
                                app.subscanner.android.core.FreeEngineMode.WARP -> "WA"
                                app.subscanner.android.core.FreeEngineMode.PSIPHON -> "PS"
                                app.subscanner.android.core.FreeEngineMode.TOR -> "TO"
                            }
                        } else if (isFirefox) {
                            when {
                                fxState.selection.length == 2 -> fxState.selection.uppercase()
                                fxState.exitCountryCode.length == 2 -> fxState.exitCountryCode.uppercase()
                                else -> "FX"
                            }
                        } else if (previewNode != null) {
                            previewNode.countryCode.ifBlank { "GL" }
                        } else "GL"
                        app.subscanner.android.ui.components.CountryCodeBadge(
                            code = if (badgeCode == "FX") "FX" else badgeCode,
                            size = 42.dp,
                            highlighted = isConnected,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (freeMode != null) {
                                    when (freeMode) {
                                        app.subscanner.android.core.FreeEngineMode.WARP -> s.engineWarp
                                        app.subscanner.android.core.FreeEngineMode.PSIPHON -> s.enginePsiphon
                                        app.subscanner.android.core.FreeEngineMode.TOR -> s.engineTor
                                    }
                                } else if (isFirefox) {
                                    when {
                                        !fxState.hasAccount -> s.firefoxLoginBtn
                                        fxState.selection == "fastest" -> "Firefox · ${s.firefoxFastest}"
                                        fxState.selectionName.isNotBlank() -> fxState.selectionName
                                        else -> "Firefox · ${s.firefoxRecommended}"
                                    }
                                } else if (previewNode != null) {
                                    previewNode.country.ifBlank { previewNode.countryCode }
                                } else {
                                    s.autoSelectFastest
                                },
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            if (freeMode != null) {
                                Text(
                                    text = when (freeMode) {
                                        app.subscanner.android.core.FreeEngineMode.TOR ->
                                            "${s.torTransportLabel}: " + when (cfg.torTransport) {
                                                app.subscanner.android.core.TorTransport.AUTO -> s.torTransportAuto
                                                app.subscanner.android.core.TorTransport.OBFS4 -> "obfs4"
                                                app.subscanner.android.core.TorTransport.WEBTUNNEL -> "WebTunnel"
                                                app.subscanner.android.core.TorTransport.SNOWFLAKE -> "Snowflake"
                                                app.subscanner.android.core.TorTransport.DIRECT -> s.torTransportDirect
                                            }
                                        app.subscanner.android.core.FreeEngineMode.PSIPHON ->
                                            if (cfg.psiphonRegion.isNotBlank()) {
                                                "${s.psiphonRegionLabel}: ${cfg.psiphonRegion.uppercase()}"
                                            } else {
                                                s.freeEnginesHint
                                            }
                                        app.subscanner.android.core.FreeEngineMode.WARP -> s.freeEnginesHint
                                    },
                                    color = c.inkMuted,
                                    fontSize = 11.sp,
                                    fontFamily = VazirmatnFontFamily,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else if (isFirefox) {
                                val subText = if (fxAcc != null) {
                                    val rem = if (!fxAcc.unlimited && fxAcc.limitBytes > 0L) {
                                        val gb = "%.1f GB".format(fxAcc.remainingBytes / (1024f * 1024f * 1024f))
                                        " · ${s.firefoxQuotaLeft(gb)}"
                                    } else ""
                                    "${fxAcc.email.ifBlank { fxAcc.name }}$rem"
                                } else {
                                    s.firefoxSwitchHint
                                }
                                Text(
                                    text = subText,
                                    color = c.inkMuted,
                                    fontSize = 11.sp,
                                    fontFamily = VazirmatnFontFamily,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else if (previewNode != null) {
                                val rem = SubParser.extractRemark(previewNode.rawConfig).ifBlank { previewNode.exitIp }
                                Text(
                                    text = "${previewNode.details.protocol.uppercase()} · ${previewNode.details.net.uppercase()} · $rem",
                                    color = c.inkMuted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Text(
                                    text = s.tapToSwitchServer,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.5.sp,
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        if (freeMode != null) {
                            // No config list behind this card; show state only.
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            isConnected -> c.statusGreen
                                            isBusy -> c.signalAmber
                                            isError -> c.statusRed
                                            else -> c.inkMuted
                                        },
                                    ),
                            )
                        } else if (!isFirefox && previewNode != null) {
                            val pingVal = if (isConnected && vpnState.pingMs > 0) vpnState.pingMs else previewNode.pingMs
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SignalBars(pingMs = pingVal)
                                Text(
                                    text = "${pingVal}ms",
                                    style = TextStyle(
                                        color = when {
                                            pingVal in 1..159 -> c.statusGreen
                                            pingVal in 160..299 -> c.signalAmber
                                            pingVal >= 300 -> c.statusRed
                                            else -> c.inkMuted
                                        },
                                        fontSize = 11.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                                ChevronEndIcon(color = c.inkMuted, size = 14.dp)
                            }
                        } else {
                            ChevronEndIcon(color = c.inkMuted, size = 15.dp)
                        }
                    }
                }
            }
        }


        // 3. Unified Live Telemetry & Controls Card (live AGSL Liquid Glass!)
        item {
            AnimatedVisibility(
                visible = isConnected || isBusy,
                enter = expandVertically(spring(dampingRatio = 0.9f, stiffness = 320f)) + fadeIn(tween(240)),
                exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)),
            ) {
                MachinedCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 20.dp,
                    backgroundColor = c.surface,
                    useLiveBackdrop = true,
                    refractDp = 9.dp,
                    bezelDp = 18.dp,
                    dispersion = 0.08f,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TelemetryMetric(
                                label = s.downloadLabel,
                                value = formatTrafficRate(vpnState.rxBytesPerSec),
                                sub = formatTotalBytes(vpnState.rxBytes),
                                color = c.statusGreen,
                                modifier = Modifier.weight(1f),
                            )
                            StatDivider()
                            TelemetryMetric(
                                label = s.uploadLabel,
                                value = formatTrafficRate(vpnState.txBytesPerSec),
                                sub = formatTotalBytes(vpnState.txBytes),
                                color = c.accent,
                                modifier = Modifier.weight(1f),
                            )
                            StatDivider()
                            TelemetryMetric(
                                label = s.pingLabel,
                                value = when {
                                    vpnState.isTestingPing -> "…"
                                    vpnState.pingMs > 0 -> "${vpnState.pingMs} ms"
                                    else -> "—"
                                },
                                sub = if (vpnState.failoverCount > 0) "FO:${vpnState.failoverCount}" else "XRAY",
                                color = when {
                                    vpnState.isTestingPing -> c.signalAmber
                                    vpnState.pingMs in 1..159 -> c.statusGreen
                                    vpnState.pingMs in 160..299 -> c.signalAmber
                                    vpnState.pingMs >= 300 -> c.statusRed
                                    else -> c.inkMuted
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        TrafficSparkline(
                            rxHistory = vpnState.rxHistory,
                            txHistory = vpnState.txHistory,
                            rxColor = c.statusGreen,
                            txColor = c.accent,
                            gridColor = c.hairline,
                            bgColor = c.consoleBg,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = isConnected && !vpnState.isTestingPing, onClick = onRetestPing),
                                shape = RoundedCornerShape(10.dp),
                                color = c.surfaceElevated,
                                border = BorderStroke(1.dp, c.hairline),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    PulseIcon(
                                        color = if (vpnState.isTestingPing) c.signalAmber else c.accent,
                                        size = 14.dp,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (vpnState.isTestingPing) s.testingPing else s.retestPing,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = isConnected, onClick = onNextNode),
                                shape = RoundedCornerShape(10.dp),
                                color = c.surfaceElevated,
                                border = BorderStroke(1.dp, c.hairline),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    NextNodeIcon(color = c.statusGreen, size = 14.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = s.nextNode,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        // Real through-tunnel speed test, beside ping.
                        // NOTE: this Row must stay a sibling of the
                        // retest/next-node Row above, not a child of it —
                        // nesting it squeezed the speed row and exploded
                        // the telemetry card height (1.2.0 device bug).
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = isConnected, onClick = onSpeedTest),
                                shape = RoundedCornerShape(10.dp),
                                color = c.surfaceElevated,
                                border = BorderStroke(1.dp, c.hairline),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    PulseIcon(
                                        color = if (vpnState.speedPhase == app.subscanner.android.core.SpeedTestPhase.DOWNLOADING || vpnState.speedPhase == app.subscanner.android.core.SpeedTestPhase.UPLOADING) c.signalAmber else c.statusGreen,
                                        size = 14.dp,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = when (vpnState.speedPhase) {
                                            app.subscanner.android.core.SpeedTestPhase.DOWNLOADING ->
                                                s.speedTestingDownload
                                            app.subscanner.android.core.SpeedTestPhase.UPLOADING ->
                                                s.speedTestingUpload
                                            app.subscanner.android.core.SpeedTestPhase.ERROR ->
                                                s.speedTestFailed
                                            else -> s.speedTestBtn
                                        },
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = if (vpnState.speedPhase == app.subscanner.android.core.SpeedTestPhase.DONE) {
                                        s.speedResult(
                                            app.subscanner.android.core.SpeedTest.formatMbps(vpnState.downloadMbps),
                                            app.subscanner.android.core.SpeedTest.formatMbps(vpnState.uploadMbps),
                                        )
                                    } else if (vpnState.speedTestBytes > 0L) {
                                        formatTotalBytes(vpnState.speedTestBytes)
                                    } else {
                                        "↓ —  ↑ — Mbps"
                                    },
                                    color = c.inkSecondary,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                )
                            }
                        }
                        Text(
                            text = s.speedTestHint,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkMuted,
                            fontSize = 10.5.sp,
                        )
                    }
                }
            }
        }

        // 5. Compact Scanner Bridge Row (live AGSL Liquid Glass!)
        item {
            val scanPct = (state.progress * 100f).roundToInt().coerceIn(0, 100)
            MachinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onSwitchToScanner),
                cornerRadius = 18.dp,
                backgroundColor = c.surface,
                useLiveBackdrop = true,
                refractDp = 8.dp,
                bezelDp = 16.dp,
                dispersion = 0.07f,
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            ReticleIcon(
                                color = if (state.isRunning) c.accent else c.inkSecondary,
                                filled = state.isRunning,
                                size = 18.dp,
                            )
                            Column {
                                Text(
                                    text = if (state.isRunning) {
                                        s.scannerSummaryRunning(scanPct)
                                    } else {
                                        s.modeScanner
                                    },
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = s.scannerSummaryIdle(state.workingCount, state.countryCount),
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                        ChevronEndIcon(color = c.inkMuted, size = 14.dp)
                    }
                    AnimatedVisibility(
                        visible = state.isRunning,
                        enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
                        exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)),
                    ) {
                        Column {
                            Spacer(Modifier.height(8.dp))
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                app.subscanner.android.ui.components.WavyLinearProgressIndicator(
                                    progress = state.progress.coerceIn(0f, 1f),
                                    color = c.accent,
                                    trackColor = c.surfaceElevated,
                                    strokeWidth = 3.8.dp,
                                    wavelength = 26.dp,
                                    amplitude = 2.8.dp,
                                    animated = !reducedMotion,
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
private fun ScannerCockpitView(
    state: ScanUiState,
    onToggleScan: () -> Unit,
    onExportAll: () -> Unit,
    onShareAll: () -> Unit,
    onClearAll: () -> Unit,
    onOpenCountries: () -> Unit,
    onSelectCountry: (CountryGroup) -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val mergedCountries = remember(state) { state.mergedCountries() }
    val fastestGroup = remember(mergedCountries) {
        mergedCountries.minByOrNull { it.bestPingMs }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 124.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Horizon telemetry gauge card
        item {
            MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp) {
                Column(modifier = Modifier.padding(18.dp)) {
                    TelemetryHorizonGauge(
                        progress = state.progress,
                        stage = state.stage,
                        isRunning = state.isRunning,
                    )
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MetricCell(
                            label = s.working,
                            value = state.workingCount.toString(),
                            highlight = state.workingCount > 0,
                            modifier = Modifier.weight(1f),
                        )
                        StatDivider()
                        MetricCell(
                            label = s.countries,
                            value = state.countryCount.toString(),
                            modifier = Modifier.weight(1f),
                        )
                        StatDivider()
                        MetricCell(
                            label = s.parsed,
                            value = state.totalParsed.toString(),
                            modifier = Modifier.weight(1f),
                        )
                        StatDivider()
                        MetricCell(
                            label = s.bestPing,
                            value = if (state.bestPingMs > 0) "${state.bestPingMs}" else "—",
                            unit = if (state.bestPingMs > 0) "ms" else null,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    AnimatedVisibility(
                        visible = state.countries.isNotEmpty(),
                        enter = expandVertically(tween(280, easing = FastOutSlowInEasing)) + fadeIn(tween(240)),
                        exit = shrinkVertically(tween(200)) + fadeOut(tween(140)),
                    ) {
                        Column {
                            Spacer(Modifier.height(14.dp))
                            LatencyDistributionStrip(countries = state.countries)
                        }
                    }
                }
            }
        }

        // Primary CTA + export/share/clear
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryPillButton(
                    text = if (state.isRunning) s.stopAndSave else s.startScan,
                    onClick = onToggleScan,
                    showDot = state.isRunning,
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = if (state.isRunning) c.statusRed else c.accent,
                    contentColor = if (state.isRunning) Color.White else c.accentInk,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompactActionChip(
                        text = s.exportAll,
                        enabled = state.countries.isNotEmpty(),
                        onClick = onExportAll,
                        modifier = Modifier.weight(1f),
                    )
                    CompactActionChip(
                        text = s.shareAll,
                        enabled = state.countries.isNotEmpty(),
                        onClick = onShareAll,
                        modifier = Modifier.weight(1f),
                    )
                    CompactActionChip(
                        text = s.clearAll,
                        enabled = state.countries.isNotEmpty() || state.logs.isNotEmpty(),
                        onClick = onClearAll,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Sleek #1 Fastest region card (crisp emerald rim instead of muddy beige slab)
        if (fastestGroup != null) {
            item {
                val topNode = fastestGroup.items.firstOrNull()
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { onSelectCountry(fastestGroup) },
                    shape = RoundedCornerShape(18.dp),
                    color = c.surface,
                    border = BorderStroke(1.2.dp, c.statusGreen.copy(alpha = 0.55f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AviationChip(text = fastestGroup.code, highlighted = true)
                                Text(
                                    text = fastestGroup.country,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (topNode != null) {
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    text = "${topNode.details.protocol.uppercase()} · ${topNode.exitIp}",
                                    style = TextStyle(
                                        color = c.inkMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    text = "${fastestGroup.bestPingMs}",
                                    style = TextStyle(
                                        color = c.statusGreen,
                                        fontSize = 26.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                                Text(
                                    text = "ms",
                                    modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
                                    color = c.inkMuted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = s.recentCountries,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (mergedCountries.isNotEmpty()) {
                    Text(
                        text = s.seeAll,
                        fontFamily = VazirmatnFontFamily,
                        color = c.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onOpenCountries)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }

        if (mergedCountries.isEmpty()) {
            item {
                MinimalEmptyState(
                    title = s.emptyCountriesTitle,
                    subtitle = s.emptyCountriesSubtitle,
                )
            }
        } else {
            items(mergedCountries.take(6), key = { it.code }) { group ->
                Box(
                    modifier = Modifier.animateItem(
                        fadeInSpec = tween(durationMillis = 220),
                        placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f),
                        fadeOutSpec = tween(durationMillis = 160),
                    ),
                ) {
                    CountryRowCard(
                        group = group,
                        isTop = group.code == fastestGroup?.code,
                        onClick = { onSelectCountry(group) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PowerReticleButton(
    status: VpnStatus,
    enabled: Boolean,
    reducedMotion: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalSubColors.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val isConnected = status == VpnStatus.CONNECTED
    val isBusy = status == VpnStatus.CONNECTING || status == VpnStatus.RECONNECTING
    val isError = status == VpnStatus.ERROR

    // One-shot bursts. They run in the composition scope (not LaunchedEffect)
    // so a fast status change cannot cancel and freeze them mid-flight, and
    // nothing ever snapTo()s: a snap is a one-frame cut, which is exactly the
    // "badly cut GIF" feel. The tap ripple has a single trigger (the tap);
    // previously CONNECTING restarted it from radius 0 mid-animation.
    val tapBurst = remember { androidx.compose.animation.core.Animatable(1f) }
    val connectedBurst = remember { androidx.compose.animation.core.Animatable(1f) }
    val buttonPunch = remember { androidx.compose.animation.core.Animatable(1f) }
    var lastStatus by remember { mutableStateOf(status) }

    fun launchBurst(anim: androidx.compose.animation.core.Animatable<Float, *>, durationMs: Int) {
        if (reducedMotion || anim.isRunning) return
        coroutineScope.launch {
            try {
                anim.snapTo(0f)
                anim.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
                )
            } finally {
                if (anim.value < 0.999f) {
                    runCatching { anim.animateTo(1f, tween(durationMillis = 180)) }
                }
            }
        }
    }

    fun launchPunch() {
        if (reducedMotion) return
        coroutineScope.launch {
            try {
                buttonPunch.animateTo(0.94f, tween(durationMillis = 100, easing = FastOutSlowInEasing))
                buttonPunch.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(dampingRatio = 0.68f, stiffness = 300f),
                )
            } finally {
                if (buttonPunch.value != 1f) {
                    runCatching {
                        buttonPunch.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 400f))
                    }
                }
            }
        }
    }

    LaunchedEffect(status) {
        val prev = lastStatus
        lastStatus = status
        if (status == VpnStatus.CONNECTED && prev != VpnStatus.CONNECTED) {
            runCatching { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) }
            launchBurst(connectedBurst, 820)
            launchPunch()
            if (!reducedMotion) {
                delay(120L)
                runCatching { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove) }
            }
        }
    }

    val pressScale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f),
        label = "vpnPowerScale",
    )

    // Continuous living motion: every animation is ALWAYS composed with a
    // fixed spec, and status only drives fade envelopes. Previously each
    // animation existed only in its own status, so entering/leaving a status
    // restarted phases from 0 and snapped values to 0/1 in one frame.
    val inf = rememberInfiniteTransition(label = "vpnHeroMotion")
    val spinDeg by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
        label = "vpnSpinAngle",
    )
    val radarPhase by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
        label = "vpnRadar",
    )
    val breatheRaw by inf.animateFloat(
        initialValue = 0.985f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(
            tween(durationMillis = 3000, easing = FastOutSlowInEasing),
            RepeatMode.Reverse,
        ),
        label = "vpnBreathe",
    )
    val orbitDeg by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(9200, easing = LinearEasing), RepeatMode.Restart),
        label = "vpnOrbit",
    )
    val busyAlpha by animateFloatAsState(
        targetValue = if (isBusy && !reducedMotion) 1f else 0f,
        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
        label = "vpnBusyAlpha",
    )
    val connectedAlpha by animateFloatAsState(
        targetValue = if (isConnected && !reducedMotion) 1f else 0f,
        animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing),
        label = "vpnConnectedAlpha",
    )
    val breatheAmp by animateFloatAsState(
        targetValue = when {
            reducedMotion -> 0f
            isConnected -> 1f
            isBusy -> 0f
            else -> 0.45f
        },
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 220f),
        label = "vpnBreatheAmp",
    )
    val breatheScale = 1f + (breatheRaw - 1f) * breatheAmp

    val outerPolygonFill by animateColorAsState(
        targetValue = when {
            isConnected -> c.statusGreen.copy(alpha = if (c.isDark) 0.19f else 0.13f)
            isBusy -> c.signalAmber.copy(alpha = if (c.isDark) 0.17f else 0.13f)
            isError -> c.statusRed.copy(alpha = if (c.isDark) 0.18f else 0.13f)
            enabled -> c.accentContainer.copy(alpha = if (c.isDark) 0.44f else 0.65f)
            else -> c.surface
        },
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "vpnOuterFill",
    )
    val outerPolygonStroke by animateColorAsState(
        targetValue = when {
            isConnected -> c.statusGreen.copy(alpha = 0.60f)
            isBusy -> c.signalAmber.copy(alpha = 0.56f)
            isError -> c.statusRed.copy(alpha = 0.50f)
            enabled -> c.accent.copy(alpha = 0.26f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "vpnOuterStroke",
    )
    val innerFill by animateColorAsState(
        targetValue = when {
            isConnected -> c.statusGreen
            isBusy -> c.surfaceElevated
            isError -> c.statusRed
            enabled -> c.primaryPill
            else -> c.surfaceElevated
        },
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "vpnInnerFill",
    )
    val iconColor by animateColorAsState(
        targetValue = when {
            isConnected -> Color(0xFF031B0B)
            isBusy -> c.signalAmber
            isError -> Color.White
            enabled -> c.primaryPillInk
            else -> c.inkMuted
        },
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "vpnIconColor",
    )
    val morphCycleMs = when {
        isBusy -> 2000
        isConnected -> 5200
        else -> 8800
    }
    // min(), not product: press (0.95) x punch used to compound to ~0.77 in one frame.
    val combinedScale = minOf(pressScale, buttonPunch.value)

    Box(
        modifier = Modifier
            .size(224.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    runCatching { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove) }
                    launchBurst(tapBurst, 700)
                    launchPunch()
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Layer 1: Expressive vector shockwaves, radar pulses, orbiting micro-dots & 18-spark connect burst
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val maxR = size.minDimension * 0.49f
            val baseR = 48.dp.toPx()

            // A) Echoing layered contour polygon when CONNECTED (pure vector depth, zero blur)
            if (connectedAlpha > 0.01f) {
                val echoPath = app.subscanner.android.ui.components.buildExpressivePolygonPath(
                    cx = cx,
                    cy = cy,
                    radius = 86.dp.toPx() * breatheScale,
                    morphPhase = (orbitDeg / 90f),
                    rotationRad = (-orbitDeg) * (PI.toFloat() / 180f),
                    samples = 64,
                )
                drawPath(
                    path = echoPath,
                    color = c.statusGreen.copy(alpha = (if (c.isDark) 0.22f else 0.16f) * connectedAlpha),
                    style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                val echoOuter = app.subscanner.android.ui.components.buildExpressivePolygonPath(
                    cx = cx,
                    cy = cy,
                    radius = 99.dp.toPx() * (2f - breatheScale * 0.99f),
                    morphPhase = (orbitDeg / 90f) + 1.5f,
                    rotationRad = (orbitDeg) * (PI.toFloat() / 180f),
                    samples = 64,
                )
                drawPath(
                    path = echoOuter,
                    color = c.accent.copy(alpha = (if (c.isDark) 0.18f else 0.14f) * connectedAlpha),
                    style = Stroke(width = 1.1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )

                // 8 orbiting micro-dots gliding around the connected polygon
                val dotOrbitR = 93.dp.toPx()
                for (i in 0 until 8) {
                    val ang = (orbitDeg + i * 45f) * (PI.toFloat() / 180f)
                    val dx = cx + dotOrbitR * cos(ang)
                    val dy = cy + dotOrbitR * sin(ang)
                    val dotColor = if (i % 2 == 0) c.statusGreen else c.accent
                    drawCircle(
                        color = dotColor.copy(alpha = (if (i % 2 == 0) 0.85f else 0.55f) * connectedAlpha),
                        radius = if (i % 2 == 0) 2.7.dp.toPx() else 1.8.dp.toPx(),
                        center = Offset(dx, dy),
                    )
                }
            }

            // B) Continuous dual radar pulse polygons + counter-rotating arcs while CONNECTING
            if (busyAlpha > 0.01f) {
                for (k in 0..1) {
                    val p = (radarPhase + k * 0.5f) % 1f
                    // Two-sided envelope: waves fade in instead of popping in at full alpha.
                    val alpha = (kotlin.math.sin(PI.toFloat() * p).let { it * it }) * 0.55f * busyAlpha
                    val r = baseR + p * (maxR - baseR)
                    val wavePath = app.subscanner.android.ui.components.buildCookiePath(
                        cx = cx,
                        cy = cy,
                        radius = r,
                        lobes = 8,
                        depth = 0.08f,
                        rotationRad = (spinDeg * 0.25f + k * 22.5f) * (PI.toFloat() / 180f),
                    )
                    drawPath(
                        path = wavePath,
                        color = (if (k == 0) c.signalAmber else c.accent).copy(alpha = alpha),
                        style = Stroke(width = (2.2f - p * 1.1f).dp.toPx(), cap = StrokeCap.Round),
                    )
                }
                val arcInset1 = 16.dp.toPx()
                drawArc(
                    color = c.signalAmber.copy(alpha = c.signalAmber.alpha * busyAlpha),
                    startAngle = spinDeg - 90f,
                    sweepAngle = 115f,
                    useCenter = false,
                    topLeft = Offset(arcInset1, arcInset1),
                    size = Size(size.width - arcInset1 * 2f, size.height - arcInset1 * 2f),
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
                val arcInset2 = 25.dp.toPx()
                drawArc(
                    color = c.accent.copy(alpha = c.accent.alpha * busyAlpha),
                    startAngle = -spinDeg * 2f + 40f,
                    sweepAngle = 72f,
                    useCenter = false,
                    topLeft = Offset(arcInset2, arcInset2),
                    size = Size(size.width - arcInset2 * 2f, size.height - arcInset2 * 2f),
                    style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // C) One-shot tap shockwave polygon ripple
            val tb = tapBurst.value
            if (tb < 0.999f) {
                val r1 = baseR + tb * (maxR - baseR)
                val a1 = ((1f - tb) * (1f - tb)) * 0.85f * kotlin.math.sin(minOf(tb / 0.14f, 1f) * PI.toFloat() / 2f)
                val tapColor = if (isConnected) c.statusRed else c.accent
                val ripple = app.subscanner.android.ui.components.buildCookiePath(
                    cx = cx,
                    cy = cy,
                    radius = r1,
                    lobes = 8,
                    depth = 0.10f,
                    rotationRad = tb * 0.6f,
                )
                drawPath(
                    path = ripple,
                    color = tapColor.copy(alpha = a1),
                    style = Stroke(width = (3.4f * (1f - tb * 0.6f)).dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // D) Celebratory CONNECTED burst: 3 staggered shockwave rings + 18 crisp radial spark particles!
            val cb = connectedBurst.value
            if (cb < 0.999f) {
                for (ring in 0..2) {
                    val start = ring * 0.14f
                    val local = ((cb - start) / (1f - start)).coerceIn(0f, 1f)
                    if (local > 0f && local < 1f) {
                        val r = baseR + local * (maxR * 1.04f - baseR)
                        val alpha = ((1f - local) * (1f - local)) * (0.90f - ring * 0.18f) * kotlin.math.sin(minOf(local / 0.16f, 1f) * PI.toFloat() / 2f)
                        val ringColor = when (ring) {
                            0 -> c.statusGreen
                            1 -> c.accent
                            else -> c.inkPrimary
                        }
                        val shock = app.subscanner.android.ui.components.buildExpressivePolygonPath(
                            cx = cx,
                            cy = cy,
                            radius = r,
                            morphPhase = local * 2f + ring * 0.8f,
                            rotationRad = local * (if (ring % 2 == 0) 0.55f else -0.45f),
                            samples = 64,
                        )
                        drawPath(
                            path = shock,
                            color = ringColor.copy(alpha = alpha),
                            style = Stroke(width = (3.6f * (1f - local * 0.65f)).dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                }

                // 18 radial capsule sparks flying outward with swirl & tapering length
                val sparkCount = 18
                for (i in 0 until sparkCount) {
                    val angle = (i.toFloat() / sparkCount) * (2f * PI.toFloat()) + cb * 0.28f
                    val speedMul = if (i % 3 == 0) 1.04f else if (i % 3 == 1) 0.88f else 0.72f
                    val headR = baseR + 10.dp.toPx() + (cb * (maxR - baseR) * speedMul)
                    val lenPx = (14.dp.toPx() * (1f - abs(cb - 0.35f).coerceIn(0f, 0.65f) / 0.65f)).coerceAtLeast(1.5f)
                    val tailR = (headR - lenPx).coerceAtLeast(baseR * 0.9f)
                    val sparkAlpha = (((1f - cb) * (1f - cb) * 1.15f) * kotlin.math.sin(minOf(cb / 0.15f, 1f) * PI.toFloat() / 2f)).coerceIn(0f, 1f)
                    val sparkColor = when (i % 3) {
                        0 -> c.statusGreen
                        1 -> c.accent
                        else -> c.inkPrimary
                    }
                    drawLine(
                        color = sparkColor.copy(alpha = sparkAlpha),
                        start = Offset(cx + tailR * cos(angle), cy + tailR * sin(angle)),
                        end = Offset(cx + headR * cos(angle), cy + headR * sin(angle)),
                        strokeWidth = (if (i % 2 == 0) 3.2f else 2.1f).dp.toPx() * (1f - cb * 0.4f),
                        cap = StrokeCap.Round,
                    )
                }
            }
        }

        // Layer 2: Outer breathing morphing Material 3 Expressive rounded polygon
        app.subscanner.android.ui.components.MorphingExpressiveBadge(
            size = 152.dp,
            fillColor = outerPolygonFill,
            strokeColor = outerPolygonStroke,
            animate = !reducedMotion && (enabled || isBusy || isConnected),
            cycleDurationMs = morphCycleMs,
            modifier = Modifier.scale(breatheScale * (0.94f + 0.06f * combinedScale)),
        )

        // Layer 3: Inner Material 3 Expressive rounded cookie power button with spring overshoot
        // Fixed lobe count; depth/rotation interpolate instead of the whole
        // silhouette swapping in one frame at the exact moment of connection.
        val innerDepth by animateFloatAsState(
            targetValue = if (isConnected) 0.095f else if (isBusy) 0.075f else 0.065f,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 260f),
            label = "vpnInnerDepth",
        )
        val innerRotation by animateFloatAsState(
            targetValue = if (isConnected) 22.5f else 0f,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 260f),
            label = "vpnInnerRotation",
        )
        val innerShape = remember(innerDepth, innerRotation) {
            app.subscanner.android.ui.components.ExpressiveCookieShape(
                lobes = 8,
                depth = innerDepth,
                rotationDeg = innerRotation,
            )
        }
        Surface(
            modifier = Modifier
                .size(98.dp)
                .scale(combinedScale),
            shape = innerShape,
            color = innerFill,
            shadowElevation = if (c.isDark) 0.dp else 5.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                PowerIcon(color = iconColor, size = 34.dp)
            }
        }
    }
}

@Composable
private fun TrafficSparkline(
    rxHistory: List<Long>,
    txHistory: List<Long>,
    rxColor: Color,
    txColor: Color,
    gridColor: Color,
    bgColor: Color,
) {
    val rxData = if (rxHistory.size >= 2) rxHistory else List(30) { 0L }
    val txData = if (txHistory.size >= 2) txHistory else List(30) { 0L }
    val maxVal = (maxOf(rxData.maxOrNull() ?: 0L, txData.maxOrNull() ?: 0L)).coerceAtLeast(1024L).toFloat()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(1.dp, gridColor, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawLine(gridColor, Offset(0f, h * 0.5f), Offset(w, h * 0.5f), strokeWidth = 0.7.dp.toPx())

            fun buildPath(data: List<Long>): Path {
                val n = data.size.coerceAtLeast(2)
                val path = Path()
                for (i in 0 until n) {
                    val x = (i.toFloat() / (n - 1)) * w
                    val norm = (data[i].toFloat() / maxVal).coerceIn(0f, 1f)
                    val y = h - norm * (h - 3.dp.toPx()) - 1.5.dp.toPx()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                return path
            }

            drawPath(
                path = buildPath(txData),
                color = txColor.copy(alpha = 0.85f),
                style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(
                path = buildPath(rxData),
                color = rxColor,
                style = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

@Composable
private fun TelemetryMetric(
    label: String,
    value: String,
    sub: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val c = LocalSubColors.current
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            fontFamily = VazirmatnFontFamily,
            color = c.inkMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = value,
                style = TextStyle(
                    color = color,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                ),
                maxLines = 1,
            )
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = sub,
                color = c.inkMuted,
                fontSize = 9.5.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun StatDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(28.dp)
            .background(LocalSubColors.current.hairline),
    )
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    highlight: Boolean = false,
) {
    val c = LocalSubColors.current
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = value,
                    style = TextStyle(
                        color = if (highlight) c.statusGreen else c.inkPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                )
                if (unit != null) {
                    Text(
                        text = unit,
                        modifier = Modifier.padding(start = 1.dp, bottom = 2.dp),
                        color = c.inkMuted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            fontFamily = VazirmatnFontFamily,
            color = c.inkMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CompactActionChip(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalSubColors.current
    MachinedCard(
        modifier = modifier
            .height(40.dp)
            .clickable(enabled = enabled, onClick = onClick),
        cornerRadius = 11.dp,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            Text(
                text = text,
                fontFamily = VazirmatnFontFamily,
                color = if (enabled) c.inkPrimary else c.inkMuted.copy(alpha = 0.5f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun CountryRowCard(
    group: CountryGroup,
    isTop: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current

    MachinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        cornerRadius = 15.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            app.subscanner.android.ui.components.CountryCodeBadge(
                code = group.code,
                size = 38.dp,
                highlighted = isTop,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Text(
                        text = group.country,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    AviationChip(text = group.code, highlighted = isTop)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${group.count} ${s.nodesUnit} · avg ${group.avgPingMs}ms",
                    style = TextStyle(
                        color = c.inkMuted,
                        fontSize = 11.sp,
                        fontFamily = VazirmatnFontFamily,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SignalBars(pingMs = group.bestPingMs)
                Text(
                    text = "${group.bestPingMs}ms",
                    style = TextStyle(
                        color = when {
                            group.bestPingMs < 160 -> c.statusGreen
                            group.bestPingMs < 280 -> c.signalAmber
                            else -> c.inkSecondary
                        },
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }
}

private fun formatTrafficRate(bytesPerSec: Long): String = when {
    bytesPerSec >= 1024L * 1024L -> "%.1f MB/s".format(bytesPerSec / (1024f * 1024f))
    bytesPerSec >= 1024L -> "${bytesPerSec / 1024L} KB/s"
    else -> "$bytesPerSec B/s"
}

private fun formatTotalBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024f * 1024f * 1024f))
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024f * 1024f))
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}

private fun formatSessionDuration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0L)
    val h = s / 3600L
    val m = (s % 3600L) / 60L
    val sec = s % 60L
    return "%02d:%02d:%02d".format(h, m, sec)
}
