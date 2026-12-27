package app.subscanner.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.subscanner.android.core.AppUpdater
import app.subscanner.android.core.CountryGroup
import app.subscanner.android.core.ResultsExporter
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.scan.ScanManager
import app.subscanner.android.vpn.VpnManager
import kotlinx.coroutines.launch
import app.subscanner.android.ui.ExportHelper
import app.subscanner.android.ui.components.AppTab
import app.subscanner.android.ui.components.BottomNavBar
import app.subscanner.android.ui.screens.CountriesScreen
import app.subscanner.android.ui.screens.CountryDetailSheet
import app.subscanner.android.ui.screens.FirefoxSheet
import app.subscanner.android.ui.screens.FirefoxSheetTab
import app.subscanner.android.ui.screens.HomeScreen
import app.subscanner.android.ui.screens.LogsScreen
import app.subscanner.android.ui.screens.SettingsScreen
import app.subscanner.android.ui.screens.SourcesScreen
import app.subscanner.android.ui.screens.SplitTunnelSheet
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.SubScannerTheme

class MainActivity : ComponentActivity() {
    private val pendingOpenTxtUri = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            pendingOpenTxtUri.value = extractIncomingTxtUri(intent)
        }
        setContent {
            val uiState by ScanManager.state.collectAsStateWithLifecycle()
            SubScannerTheme(
                themeMode = uiState.settings.themeMode,
                language = uiState.settings.language,
                accentPreset = uiState.settings.accentPreset,
            ) {
                val isDark = LocalSubColors.current.isDark
                LaunchedEffect(isDark) {
                    val style = if (isDark) {
                        androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        androidx.activity.SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT,
                        )
                    }
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                }
                SubScannerRoot(
                    incomingTxtUri = pendingOpenTxtUri.value,
                    onConsumeIncomingTxtUri = { pendingOpenTxtUri.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingTxtUri(intent)?.let { uri ->
            pendingOpenTxtUri.value = uri
        }
    }

    private fun extractIncomingTxtUri(intent: Intent?): Uri? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
                }
                streamUri ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            }
            else -> null
        }
    }
}

@Composable
private fun SubScannerRoot(
    incomingTxtUri: Uri?,
    onConsumeIncomingTxtUri: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current
    val state by ScanManager.state.collectAsStateWithLifecycle()
    val updateState by AppUpdater.state.collectAsStateWithLifecycle()
    val vpnState by VpnManager.state.collectAsStateWithLifecycle()
    val fxState by app.subscanner.android.firefox.FirefoxCoreManager.state.collectAsStateWithLifecycle()

    var currentTab by remember { mutableStateOf(AppTab.HOME) }
    var selectedCountry by remember { mutableStateOf<CountryGroup?>(null) }
    var selectedPrivateSubId by remember { mutableStateOf<String?>(null) }
    var pendingSaveContent by remember { mutableStateOf<String?>(null) }
    var splitTunnelOpen by remember { mutableStateOf(false) }
    var firefoxSheetOpen by remember { mutableStateOf(false) }
    var firefoxSheetTab by remember { mutableStateOf(FirefoxSheetTab.ACCOUNTS) }
    var pendingVpnNode by remember { mutableStateOf<VerifiedNode?>(null) }
    var backupDialogMode by remember { mutableStateOf<String?>(null) } // "export" or "import"
    var backupPassphrase by remember { mutableStateOf("") }
    var backupEnvelopeToImport by remember { mutableStateOf<String?>(null) }
    var backupErrorText by remember { mutableStateOf("") }
    val signerFingerprintHex = remember(context) {
        app.subscanner.android.core.SignerInfo.getInstalledSignerSha256(context)
    }
    val signerFingerprintFormatted = remember(signerFingerprintHex) {
        app.subscanner.android.core.SignerInfo.formatColonFingerprint(signerFingerprintHex)
    }
    val isFa = state.settings.language == app.subscanner.android.core.AppLanguage.FA

    val vpnPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        val node = pendingVpnNode
        pendingVpnNode = null
        if (res.resultCode == android.app.Activity.RESULT_OK && node != null) {
            VpnManager.startVpn(context, node)
        }
    }

    fun requestConnectVpn(node: VerifiedNode) {
        val isActive = vpnState.status == VpnStatus.CONNECTED ||
            vpnState.status == VpnStatus.CONNECTING ||
            vpnState.status == VpnStatus.RECONNECTING
        if (isActive && vpnState.activeNode?.details?.dedupKey() == node.details.dedupKey()) {
            VpnManager.stopVpn(context)
            return
        }
        val prep = VpnManager.prepareVpnIntent(context)
        if (prep != null) {
            pendingVpnNode = node
            vpnPermLauncher.launch(prep)
        } else if (isActive) {
            VpnManager.switchNode(context, node)
        } else {
            VpnManager.startVpn(context, node)
        }
    }

    // Notification permission on Android 13+
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Scan works even if denied */ }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        // Auto-start background Xray scan (keeping cached results visible) and ping Firefox servers simultaneously
        ScanManager.autoStartOnLaunch(context)
        launch {
            app.subscanner.android.firefox.FirefoxCoreManager.autoPingOnLaunch(context)
        }
    }

    // Handle external "Open with -> Sub Scanner" or Share .txt file
    LaunchedEffect(incomingTxtUri) {
        val uri = incomingTxtUri ?: return@LaunchedEffect
        onConsumeIncomingTxtUri()
        currentTab = AppTab.LINKS
        ScanManager.importTextFile(context, uri) { imported ->
            if (imported != null) {
                Toast.makeText(context, s.txtImportedToast(imported.fileName, imported.configCount), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, s.txtInvalidToast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // SAF save-as launcher (never requires WRITE_EXTERNAL_STORAGE!)
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val content = pendingSaveContent
        pendingSaveContent = null
        if (uri != null && content != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(context, s.savedToast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // SAF open-document launcher for importing local .txt config lists
    val importTxtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            ScanManager.importTextFile(context, uri) { imported ->
                if (imported != null) {
                    Toast.makeText(context, s.txtImportedToast(imported.fileName, imported.configCount), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, s.txtInvalidToast, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrNull()
            if (text.isNullOrBlank()) {
                Toast.makeText(
                    context,
                    if (isFa) "فایل بکاپ خوانده نشد." else "Could not read backup file.",
                    Toast.LENGTH_LONG,
                ).show()
            } else {
                backupEnvelopeToImport = text
                backupPassphrase = ""
                backupErrorText = ""
                backupDialogMode = "import"
            }
        }
    }

    fun startOrStop() {
        if (state.isRunning) {
            ScanManager.stopScan()
        } else {
            ScanManager.startScan(context)
        }
    }

    // Keep open bottom sheet synced with live scan results
    val activeSheetGroup = selectedCountry?.let { opened ->
        state.countries.firstOrNull { it.code == opened.code }
    }
    val activePrivateSub = selectedPrivateSubId?.let { id ->
        state.privateSubs.firstOrNull { it.id == id }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .statusBarsPadding(),
    ) {
        Crossfade(
            targetState = currentTab,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 160),
            modifier = Modifier.fillMaxSize(),
            label = "tabFade",
        ) { tab ->
                    when (tab) {
                        AppTab.HOME -> HomeScreen(
                            state = state,
                            vpnState = vpnState,
                            fxState = fxState,
                            onSwitchEngine = { engine ->
                                ScanManager.updateSettings { it.copy(vpnEngine = engine) }
                            },
                            onOpenFirefoxSheet = { tabToOpen ->
                                firefoxSheetTab = tabToOpen
                                firefoxSheetOpen = true
                            },
                            onToggleScan = ::startOrStop,
                            onToggleVpn = {
                                val isActive = vpnState.status == VpnStatus.CONNECTED ||
                                    vpnState.status == VpnStatus.CONNECTING ||
                                    vpnState.status == VpnStatus.RECONNECTING
                                if (isActive) {
                                    VpnManager.stopVpn(context)
                                } else if (state.settings.vpnEngine == app.subscanner.android.core.VpnEngine.FIREFOX) {
                                    if (!fxState.hasAccount) {
                                        firefoxSheetTab = FirefoxSheetTab.ACCOUNTS
                                        firefoxSheetOpen = true
                                    } else {
                                        requestConnectVpn(VpnManager.firefoxPlaceholderNode())
                                    }
                                } else {
                                    val best = VpnManager.pickBestCandidate()
                                    if (best != null) {
                                        requestConnectVpn(best)
                                    } else {
                                        Toast.makeText(context, s.noNodeToConnect, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onRetestPing = { VpnManager.retestPing(context) },
                            onNextNode = { VpnManager.nextNode(context) },
                            onReloadVpn = {
                                VpnManager.reloadVpn(context)
                                Toast.makeText(context, s.reloadToast, Toast.LENGTH_SHORT).show()
                            },
                            onUpdateSettings = ScanManager::updateSettings,
                            onOpenSplitTunnel = { splitTunnelOpen = true },
                            onCopyExitIp = { ip ->
                                if (ip.isNotBlank()) {
                                    ExportHelper.copyText(context, "exit_ip", ip)
                                    Toast.makeText(context, s.exitIpCopiedToast, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onExportAll = {
                                if (state.countries.isNotEmpty()) {
                                    pendingSaveContent = ExportHelper.formatAll(state.countries)
                                    saveLauncher.launch("SubScanner_All_Countries.txt")
                                }
                            },
                            onShareAll = {
                                if (state.countries.isNotEmpty()) {
                                    ExportHelper.shareTxtFile(
                                        context,
                                        "SubScanner_All_Countries.txt",
                                        ExportHelper.formatAll(state.countries),
                                        s.shareAll,
                                    )
                                }
                            },
                            onClearAll = {
                                ScanManager.clearAll()
                                Toast.makeText(context, s.clearedToast, Toast.LENGTH_SHORT).show()
                            },
                            onOpenCountries = { currentTab = AppTab.COUNTRIES },
                            onSelectCountry = { selectedCountry = it },
                        )
                        AppTab.LINKS -> SourcesScreen(
                            state = state,
                            onUpdateLinks = ScanManager::updateLinks,
                            onImportTxt = {
                                importTxtLauncher.launch(arrayOf("text/plain", "text/*", "application/octet-stream"))
                            },
                            onRemoveImportedFile = ScanManager::removeImportedFile,
                            onScanNow = {
                                if (!state.isRunning) ScanManager.startScan(context)
                                currentTab = AppTab.HOME
                            },
                        )
                        AppTab.COUNTRIES -> CountriesScreen(
                            state = state,
                            activeNodeKey = vpnState.activeNode?.details?.dedupKey()
                                ?.takeIf { vpnState.status == VpnStatus.CONNECTED || vpnState.status == VpnStatus.CONNECTING || vpnState.status == VpnStatus.RECONNECTING },
                            onSelectCountry = { selectedCountry = it },
                            onSelectPrivateSub = { selectedPrivateSubId = it.id },
                            onRefreshPrivateSub = { id ->
                                ScanManager.refreshPrivateSub(id) { sub ->
                                    if (sub != null && sub.lastError.isEmpty()) {
                                        Toast.makeText(
                                            context,
                                            if (isFa) "به‌روز شد: ${sub.configCount} کانفیگ" else "Refreshed: ${sub.configCount} configs",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    } else if (sub != null) {
                                        Toast.makeText(context, sub.lastError, Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            onRefreshAllPrivateSubs = ScanManager::refreshAllPrivateSubs,
                            onRemovePrivateSub = { id ->
                                if (selectedPrivateSubId == id) selectedPrivateSubId = null
                                ScanManager.removePrivateSub(id)
                            },
                            onConnectPinned = { pinned ->
                                pinned.toVerifiedNode()?.let(::requestConnectVpn)
                            },
                            onRePingPinned = { id ->
                                ScanManager.probePinnedNode(id) { probed ->
                                    if (probed != null) {
                                        Toast.makeText(
                                            context,
                                            s.pingTestedToast(probed.countryCode, probed.lastPingMs),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    } else {
                                        Toast.makeText(context, s.pingUnreachable, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onScanAllPinned = {
                                ScanManager.probeAllPinnedNodes { ok, total ->
                                    Toast.makeText(
                                        context,
                                        s.scanPinnedDoneToast(ok, total),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                            onRemovePinned = { id ->
                                ScanManager.removePinnedNode(id)
                                Toast.makeText(context, s.pinRemovedToast, Toast.LENGTH_SHORT).show()
                            },
                            onPasteSingleConfig = {
                                val raw = ExportHelper.readClipboardText(context)
                                val rawConfigs = app.subscanner.android.core.SubParser.extractConfigLines(raw)
                                val nonConfigText = raw.lineSequence()
                                    .filterNot { line ->
                                        val t = line.trim()
                                        app.subscanner.android.core.SubParser.SUPPORTED_SCHEMES.any { t.startsWith(it, ignoreCase = true) }
                                    }
                                    .joinToString("\n")
                                val subUrls = if (rawConfigs.isEmpty()) {
                                    app.subscanner.android.core.SubParser.extractSubscriptionUrls(raw)
                                } else {
                                    app.subscanner.android.core.SubParser.extractSubscriptionUrls(nonConfigText)
                                }
                                var singleId: String? = null
                                val added = if (rawConfigs.isNotEmpty()) {
                                    ScanManager.addMultiplePinnedFromRawConfig(raw) { ok, total ->
                                        if (total == 1) {
                                            if (ok > 0) {
                                                val probed = ScanManager.state.value.pinnedNodes.firstOrNull {
                                                    it.id == singleId && it.lastPingMs > 0
                                                }
                                                val msg = if (probed != null) {
                                                    s.pingTestedToast(probed.countryCode, probed.lastPingMs)
                                                } else {
                                                    s.scanPinnedDoneToast(ok, total)
                                                }
                                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                            } else {
                                                Toast.makeText(context, s.pingUnreachable, Toast.LENGTH_SHORT).show()
                                            }
                                        } else {
                                            Toast.makeText(context, s.scanPinnedDoneToast(ok, total), Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                } else emptyList()
                                singleId = added.firstOrNull()?.id

                                if (subUrls.isNotEmpty()) {
                                    subUrls.forEach { subUrl ->
                                        ScanManager.addPrivateSub("", subUrl) { sub ->
                                            if (sub != null && sub.lastError.isEmpty()) {
                                                Toast.makeText(
                                                    context,
                                                    if (isFa) {
                                                        "ساب «${sub.name}» اضافه شد (${sub.configCount} کانفیگ)"
                                                    } else {
                                                        "Imported ${sub.name} (${sub.configCount} configs)"
                                                    },
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            } else if (sub != null) {
                                                Toast.makeText(context, sub.lastError, Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }
                                    if (added.isEmpty()) {
                                        Toast.makeText(
                                            context,
                                            if (isFa) "در حال دریافت ${subUrls.size} ساب شخصی..." else "Importing ${subUrls.size} subscription(s)...",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }

                                if (added.isEmpty() && subUrls.isEmpty()) {
                                    Toast.makeText(context, s.pasteConfigInvalid, Toast.LENGTH_SHORT).show()
                                } else if (added.size == 1 && subUrls.isEmpty()) {
                                    val first = added.first()
                                    Toast.makeText(
                                        context,
                                        "${s.pasteConfigSuccess(first.remark.ifBlank { first.exitIp })} · ${s.probingPing}",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else if (added.size > 1) {
                                    Toast.makeText(
                                        context,
                                        "${s.pasteMultipleSuccess(added.size)} · ${s.probingPing}",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        )
                        AppTab.LOGS -> LogsScreen(
                            state = state,
                            onCopyLogs = {
                                val text = state.logs.joinToString("\n") { "[${it.timestamp}] ${it.message}" }
                                ExportHelper.copyText(context, "logs", text)
                                Toast.makeText(context, s.copiedToast, Toast.LENGTH_SHORT).show()
                            },
                            onExportSanitizedLogs = {
                                val sanitized = app.subscanner.android.core.BackupManager.formatSanitizedLogs(
                                    logs = state.logs,
                                    versionName = BuildConfig.VERSION_NAME,
                                    versionCode = BuildConfig.VERSION_CODE,
                                )
                                ExportHelper.shareTxtFile(
                                    context,
                                    "SubScanner_BugReport_${BuildConfig.VERSION_NAME}.txt",
                                    sanitized,
                                    if (isFa) "گزارش باگ پاک‌سازی‌شده" else "Sanitized bug report",
                                )
                            },
                            onClearLogs = ScanManager::clearLogsOnly,
                        )
                        AppTab.SETTINGS -> SettingsScreen(
                            state = state,
                            updateState = updateState,
                            fxState = fxState,
                            onOpenFirefox = {
                                firefoxSheetTab = FirefoxSheetTab.ACCOUNTS
                                firefoxSheetOpen = true
                            },
                            onUpdateSettings = ScanManager::updateSettings,
                            onOpenSplitTunnel = { splitTunnelOpen = true },
                            onOpenSystemVpnSettings = {
                                runCatching {
                                    context.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS))
                                }
                            },
                            onOpenBatterySettings = {
                                runCatching {
                                    context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                }
                            },
                            onCheckUpdate = {
                                AppUpdater.checkForUpdate(
                                    context = context,
                                    currentVersionCode = BuildConfig.VERSION_CODE,
                                    currentVersionName = BuildConfig.VERSION_NAME,
                                )
                            },
                            onInstallUpdate = {
                                AppUpdater.downloadAndInstall(context)
                            },
                            onOpenDriveFolder = {
                                runCatching {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdater.DRIVE_FOLDER_URL))
                                    context.startActivity(intent)
                                }
                            },
                            onExportBackup = {
                                backupPassphrase = ""
                                backupErrorText = ""
                                backupDialogMode = "export"
                            },
                            onImportBackup = {
                                importBackupLauncher.launch(arrayOf("*/*"))
                            },
                            signerFingerprint = signerFingerprintFormatted,
                            onCopyFingerprint = {
                                ExportHelper.copyText(context, "signer_sha256", signerFingerprintFormatted)
                                Toast.makeText(context, s.copiedToast, Toast.LENGTH_SHORT).show()
                            },
                            showMigrationBanner = BuildConfig.DEBUG,
                        )
                    }
                }

        // Layer 2: Floating sleek bottom navigation dock
        Box(modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter)) {
            BottomNavBar(current = currentTab, onSelect = { currentTab = it })
        }
    }

    if (activeSheetGroup != null) {
        val pinnedIds = remember(state.pinnedNodes) { state.pinnedNodes.map { it.id }.toSet() }
        val activeKey = vpnState.activeNode?.details?.dedupKey()
            ?.takeIf { vpnState.status == VpnStatus.CONNECTED || vpnState.status == VpnStatus.CONNECTING || vpnState.status == VpnStatus.RECONNECTING }
        CountryDetailSheet(
            group = activeSheetGroup,
            pinnedIds = pinnedIds,
            activeNodeKey = activeKey,
            onDismiss = { selectedCountry = null },
            onConnectNode = { node ->
                requestConnectVpn(node)
                selectedCountry = null
            },
            onTogglePin = { node ->
                val added = ScanManager.togglePinNode(node)
                Toast.makeText(context, if (added) s.pinSavedToast else s.pinRemovedToast, Toast.LENGTH_SHORT).show()
            },
            onCopyNode = { node ->
                ExportHelper.copyText(context, "config", node.rawConfig)
                Toast.makeText(context, s.copiedToast, Toast.LENGTH_SHORT).show()
            },
            onCopyAll = {
                ExportHelper.copyText(context, activeSheetGroup.code, ExportHelper.formatCountry(activeSheetGroup))
                Toast.makeText(context, s.copiedToast, Toast.LENGTH_SHORT).show()
            },
            onShare = {
                val safe = ResultsExporter.safeCountryCode(activeSheetGroup.code)
                ExportHelper.shareTxtFile(
                    context,
                    "${safe}_SubScanner.txt",
                    ExportHelper.formatCountry(activeSheetGroup),
                    activeSheetGroup.country,
                )
            },
            onSaveFile = {
                val safe = ResultsExporter.safeCountryCode(activeSheetGroup.code)
                pendingSaveContent = ExportHelper.formatCountry(activeSheetGroup)
                saveLauncher.launch("${safe}_SubScanner.txt")
            },
            onDelete = {
                ScanManager.deleteCountry(activeSheetGroup.code)
                selectedCountry = null
            },
        )
    }

    if (activePrivateSub != null) {
        val pinnedIds = state.pinnedNodes.map { it.id }.toSet()
        val activeKey = vpnState.activeNode?.details?.dedupKey()
            ?.takeIf { vpnState.status == VpnStatus.CONNECTED || vpnState.status == VpnStatus.CONNECTING || vpnState.status == VpnStatus.RECONNECTING }
        app.subscanner.android.ui.screens.PrivateSubDetailSheet(
            sub = activePrivateSub,
            isFa = isFa,
            isRefreshing = activePrivateSub.id in state.refreshingSubIds,
            isProbing = activePrivateSub.id in state.probingSubIds,
            verifiedResults = state.privateSubNodeResults[activePrivateSub.id].orEmpty(),
            pinnedIds = pinnedIds,
            activeNodeKey = activeKey,
            onDismiss = { selectedPrivateSubId = null },
            onRefresh = {
                ScanManager.refreshPrivateSub(activePrivateSub.id) { sub ->
                    if (sub != null && sub.lastError.isEmpty()) {
                        Toast.makeText(
                            context,
                            if (isFa) "به‌روز شد: ${sub.configCount} کانفیگ" else "Refreshed: ${sub.configCount} configs",
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else if (sub != null) {
                        Toast.makeText(context, sub.lastError, Toast.LENGTH_LONG).show()
                    }
                }
            },
            onProbeAll = {
                ScanManager.probePrivateSubConfigs(activePrivateSub.id) { ok, total ->
                    Toast.makeText(context, s.scanPinnedDoneToast(ok, total), Toast.LENGTH_SHORT).show()
                }
            },
            onDelete = {
                ScanManager.removePrivateSub(activePrivateSub.id)
                selectedPrivateSubId = null
            },
            onConnectNode = { node ->
                requestConnectVpn(node)
                selectedPrivateSubId = null
            },
            onTogglePin = { node ->
                val added = ScanManager.togglePinNode(node)
                Toast.makeText(context, if (added) s.pinSavedToast else s.pinRemovedToast, Toast.LENGTH_SHORT).show()
            },
            onCopyRaw = { rawCfg ->
                ExportHelper.copyText(context, "config", rawCfg)
                Toast.makeText(context, s.copiedToast, Toast.LENGTH_SHORT).show()
            },
        )
    }

    if (splitTunnelOpen) {
        SplitTunnelSheet(
            mode = state.settings.splitTunnelMode,
            onChangeMode = { nextMode ->
                ScanManager.updateSettings { it.copy(splitTunnelMode = nextMode) }
            },
            selectedPackages = state.settings.splitTunnelPackages,
            onTogglePackage = { pkg ->
                ScanManager.updateSettings { st ->
                    val next = st.splitTunnelPackages.toMutableSet()
                    if (!next.add(pkg)) next.remove(pkg)
                    st.copy(splitTunnelPackages = next)
                }
            },
            onDismiss = { splitTunnelOpen = false },
        )
    }

    if (firefoxSheetOpen) {
        FirefoxSheet(
            fxState = fxState,
            initialTab = firefoxSheetTab,
            onDismiss = { firefoxSheetOpen = false },
        )
    }

    val dialogMode = backupDialogMode
    if (dialogMode != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                backupDialogMode = null
                backupPassphrase = ""
                backupEnvelopeToImport = null
                backupErrorText = ""
            },
            containerColor = c.sheetSurface,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = {
                androidx.compose.material3.Text(
                    text = if (dialogMode == "export") {
                        if (isFa) "رمز بکاپ رمزدار" else "Encrypt Backup"
                    } else {
                        if (isFa) "بازگردانی بکاپ رمزدار" else "Restore Backup"
                    },
                    fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                )
            },
            text = {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.Text(
                        text = if (dialogMode == "export") {
                            if (isFa) "یک رمز برای رمزگذاری بکاپ وارد کنید (برای بازگردانی روی نسخه جدید لازم است)." else "Enter a passphrase to encrypt your backup."
                        } else {
                            if (isFa) "رمز فایل بکاپ را وارد کنید. در صورت خطا، داده‌های فعلی دست‌نخورده می‌مانند." else "Enter the backup passphrase. Existing data stays intact on error."
                        },
                        fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = backupPassphrase,
                        onValueChange = {
                            backupPassphrase = it
                            backupErrorText = ""
                        },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        placeholder = {
                            androidx.compose.material3.Text(
                                if (isFa) "رمز عبور" else "Passphrase",
                                fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                            )
                        },
                    )
                    if (backupErrorText.isNotEmpty()) {
                        androidx.compose.material3.Text(
                            text = backupErrorText,
                            color = c.statusRed,
                            fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                        )
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val pw = backupPassphrase.trim()
                        if (pw.isEmpty()) {
                            backupErrorText = if (isFa) "رمز عبور نباید خالی باشد." else "Passphrase cannot be empty."
                            return@TextButton
                        }
                        if (dialogMode == "export") {
                            try {
                                val encrypted = app.subscanner.android.core.BackupManager.exportEncrypted(
                                    payload = ScanManager.buildBackupPayload(),
                                    passphrase = pw,
                                    appVersionCode = BuildConfig.VERSION_CODE,
                                    appVersionName = BuildConfig.VERSION_NAME,
                                )
                                pendingSaveContent = encrypted
                                backupDialogMode = null
                                backupPassphrase = ""
                                backupErrorText = ""
                                saveLauncher.launch("SubScanner_Backup_v${BuildConfig.VERSION_NAME}.ssbackup.txt")
                            } catch (e: Exception) {
                                backupErrorText = e.message ?: "Export failed"
                            }
                        } else {
                            val env = backupEnvelopeToImport.orEmpty()
                            try {
                                val restored = app.subscanner.android.core.BackupManager.importEncrypted(env, pw)
                                ScanManager.applyBackupPayload(restored)
                                backupDialogMode = null
                                backupPassphrase = ""
                                backupEnvelopeToImport = null
                                backupErrorText = ""
                                Toast.makeText(
                                    context,
                                    if (isFa) {
                                        "بکاپ بازیابی شد (${restored.pinnedNodes.size} پین، ${restored.privateSubs.size} ساب خصوصی)"
                                    } else {
                                        "Restored (${restored.pinnedNodes.size} pinned, ${restored.privateSubs.size} subs)"
                                    },
                                    Toast.LENGTH_LONG,
                                ).show()
                            } catch (e: app.subscanner.android.core.BackupManager.BackupException) {
                                backupErrorText = when (e.error) {
                                    app.subscanner.android.core.BackupManager.BackupError.EMPTY_PASSPHRASE ->
                                        if (isFa) "رمز عبور نباید خالی باشد." else "Passphrase cannot be empty."
                                    app.subscanner.android.core.BackupManager.BackupError.WRONG_PASSPHRASE ->
                                        if (isFa) "رمز اشتباه است یا فایل دست‌کاری شده؛ داده‌های فعلی دست‌نخورده باقی ماندند." else "Incorrect passphrase or tampered file; current data unchanged."
                                    app.subscanner.android.core.BackupManager.BackupError.UNSUPPORTED_NEW_VERSION ->
                                        if (isFa) "این بکاپ متعلق به نسخه جدیدتری از برنامه است؛ ابتدا برنامه را آپدیت کنید." else "This backup is from a newer app version; update first."
                                    app.subscanner.android.core.BackupManager.BackupError.CORRUPT_FILE ->
                                        if (isFa) "فایل بکاپ خراب یا نامعتبر است؛ داده‌های فعلی دست‌نخورده باقی ماندند." else "Corrupt or invalid backup file; current data unchanged."
                                }
                            }
                        }
                    },
                ) {
                    androidx.compose.material3.Text(
                        if (dialogMode == "export") {
                            if (isFa) "ذخیره بکاپ" else "Save"
                        } else {
                            if (isFa) "بازگردانی" else "Restore"
                        },
                        color = c.accent,
                        fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        backupDialogMode = null
                        backupPassphrase = ""
                        backupEnvelopeToImport = null
                        backupErrorText = ""
                    },
                ) {
                    androidx.compose.material3.Text(
                        if (isFa) "انصراف" else "Cancel",
                        color = c.inkSecondary,
                        fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                    )
                }
            },
        )
    }
}
