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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.AppUpdater
import app.subscanner.android.core.BackupManager
import app.subscanner.android.core.ResultsExporter
import app.subscanner.android.core.SignerInfo
import app.subscanner.android.core.SubParser
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.VpnEngine
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.firefox.FirefoxCoreManager
import app.subscanner.android.scan.ScanManager
import app.subscanner.android.ui.ExportHelper
import app.subscanner.android.ui.components.AppTab
import app.subscanner.android.ui.components.BottomNavBar
import app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator
import app.subscanner.android.ui.screens.CountriesScreen
import app.subscanner.android.ui.screens.CountryDetailSheet
import app.subscanner.android.ui.screens.FirefoxSheet
import app.subscanner.android.ui.screens.FirefoxSheetTab
import app.subscanner.android.ui.screens.HomeScreen
import app.subscanner.android.ui.screens.LogsScreen
import app.subscanner.android.ui.screens.PrivateSubDetailSheet
import app.subscanner.android.ui.screens.SettingsScreen
import app.subscanner.android.ui.screens.SourcesScreen
import app.subscanner.android.ui.screens.SplitTunnelSheet
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.SubScannerTheme
import app.subscanner.android.ui.theme.VazirmatnFontFamily
import app.subscanner.android.vpn.VpnManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class MainActivity : ComponentActivity() {
    private val pendingOpenTxtUri = mutableStateOf<Uri?>(null)
    private val pendingSharedText = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            pendingOpenTxtUri.value = extractIncomingTxtUri(intent)
            if (pendingOpenTxtUri.value == null) {
                pendingSharedText.value = extractIncomingSharedText(intent)
            }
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
                    incomingSharedText = pendingSharedText.value,
                    onConsumeIncomingSharedText = { pendingSharedText.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val uri = extractIncomingTxtUri(intent)
        if (uri != null) {
            pendingOpenTxtUri.value = uri
        } else {
            extractIncomingSharedText(intent)?.let { pendingSharedText.value = it }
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

    private fun extractIncomingSharedText(intent: Intent?): String? {
        if (intent == null || intent.action != Intent.ACTION_SEND) return null
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        return text?.takeIf { it.isNotEmpty() }
    }
}

@Composable
private fun SubScannerRoot(
    incomingTxtUri: Uri?,
    onConsumeIncomingTxtUri: () -> Unit,
    incomingSharedText: String?,
    onConsumeIncomingSharedText: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val state by ScanManager.state.collectAsStateWithLifecycle()
    val updateState by AppUpdater.state.collectAsStateWithLifecycle()
    val vpnState by VpnManager.state.collectAsStateWithLifecycle()
    val fxState by FirefoxCoreManager.state.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.HOME) }
    var selectedCountryCode by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPrivateSubId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSaveContent by remember { mutableStateOf<String?>(null) }
    var splitTunnelOpen by rememberSaveable { mutableStateOf(false) }
    var firefoxSheetOpen by rememberSaveable { mutableStateOf(false) }
    var firefoxSheetTab by rememberSaveable { mutableStateOf(FirefoxSheetTab.ACCOUNTS) }
    var pendingVpnNode by remember { mutableStateOf<VerifiedNode?>(null) }
    var backupDialogMode by rememberSaveable { mutableStateOf<String?>(null) } // "export" or "import"
    var backupPassphrase by remember { mutableStateOf("") }
    var backupEnvelopeToImport by remember { mutableStateOf<String?>(null) }
    var backupErrorText by remember { mutableStateOf("") }
    var backupBusy by remember { mutableStateOf(false) }

    val signerFingerprintHex = remember(context) {
        SignerInfo.getInstalledSignerSha256(context)
    }
    val signerFingerprintFormatted = remember(signerFingerprintHex) {
        SignerInfo.formatColonFingerprint(signerFingerprintHex)
    }
    val isFa = state.settings.language == AppLanguage.FA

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

    fun importRawTextConfigsOrSubs(raw: String) {
        val rawConfigs = SubParser.extractConfigLines(raw)
        val nonConfigText = raw.lineSequence()
            .filterNot { line ->
                val t = line.trim()
                SubParser.SUPPORTED_SCHEMES.any { t.startsWith(it, ignoreCase = true) }
            }
            .joinToString("\n")
        val subUrls = if (rawConfigs.isEmpty()) {
            SubParser.extractSubscriptionUrls(raw)
        } else {
            SubParser.extractSubscriptionUrls(nonConfigText)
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
        ScanManager.autoStartOnLaunch(context)
        launch {
            val fxSelected = ScanManager.state.value.settings.vpnEngine == VpnEngine.FIREFOX
            FirefoxCoreManager.autoPingOnLaunch(context, isFirefoxSelected = fxSelected)
        }
    }

    // Handle external "Open with -> ArminNg" or Share .txt file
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

    // Handle external ACTION_SEND plain-text sharing (config links or subscription URLs)
    LaunchedEffect(incomingSharedText) {
        val text = incomingSharedText ?: return@LaunchedEffect
        onConsumeIncomingSharedText()
        currentTab = AppTab.COUNTRIES
        importRawTextConfigsOrSubs(text)
    }

    // SAF save-as launcher (writes asynchronously on IO dispatcher)
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val content = pendingSaveContent
        pendingSaveContent = null
        if (uri != null && content != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(content.toByteArray(Charsets.UTF_8))
                        } != null
                    }.getOrDefault(false)
                }
                if (ok) {
                    Toast.makeText(context, s.savedToast, Toast.LENGTH_SHORT).show()
                }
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

    // SAF open-document launcher for encrypted backup restore (reads on IO with 2 MB cap)
    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val readResult = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            val out = ByteArrayOutputStream()
                            val buf = ByteArray(16 * 1024)
                            var total = 0
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                total += n
                                if (total > BackupManager.MAX_BACKUP_FILE_BYTES) {
                                    return@runCatching Result.failure<String>(IllegalArgumentException("FILE_TOO_LARGE"))
                                }
                                out.write(buf, 0, n)
                            }
                            Result.success(out.toString(Charsets.UTF_8.name()))
                        } ?: Result.failure(IllegalStateException("UNREADABLE"))
                    }.getOrElse { Result.failure(it) }
                }
                val text = readResult.getOrNull()
                if (text.isNullOrBlank()) {
                    val tooLarge = readResult.exceptionOrNull()?.message == "FILE_TOO_LARGE"
                    Toast.makeText(
                        context,
                        when {
                            tooLarge && isFa -> "حجم فایل بکاپ بیش از ۲ مگابایت است."
                            tooLarge -> "Backup file exceeds the 2 MB limit."
                            isFa -> "فایل بکاپ خوانده نشد."
                            else -> "Could not read backup file."
                        },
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
    }

    fun startOrStop() {
        if (state.isRunning) {
            ScanManager.stopScan()
        } else {
            ScanManager.startScan(context)
        }
    }

    val activeSheetGroup = selectedCountryCode?.let { code ->
        state.countries.firstOrNull { it.code == code }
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
                        if (engine == VpnEngine.FIREFOX) {
                            scope.launch { FirefoxCoreManager.autoPingOnLaunch(context, isFirefoxSelected = true) }
                        }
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
                        } else if (state.settings.vpnEngine == VpnEngine.FIREFOX) {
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
                            saveLauncher.launch("ArminNg_All_Countries.txt")
                        }
                    },
                    onShareAll = {
                        if (state.countries.isNotEmpty()) {
                            ExportHelper.shareTxtFile(
                                context,
                                "ArminNg_All_Countries.txt",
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
                    onSelectCountry = { selectedCountryCode = it.code },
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
                    onSelectCountry = { selectedCountryCode = it.code },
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
                        importRawTextConfigsOrSubs(ExportHelper.readClipboardText(context))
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
                        val sanitized = BackupManager.formatSanitizedLogs(
                            logs = state.logs,
                            versionName = BuildConfig.VERSION_NAME,
                            versionCode = BuildConfig.VERSION_CODE,
                        )
                        ExportHelper.shareTxtFile(
                            context,
                            "ArminNg_BugReport_${BuildConfig.VERSION_NAME}.txt",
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
        Box(modifier = Modifier.align(Alignment.BottomCenter)) {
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
            onDismiss = { selectedCountryCode = null },
            onConnectNode = { node ->
                requestConnectVpn(node)
                selectedCountryCode = null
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
                    "${safe}_ArminNg.txt",
                    ExportHelper.formatCountry(activeSheetGroup),
                    activeSheetGroup.country,
                )
            },
            onSaveFile = {
                val safe = ResultsExporter.safeCountryCode(activeSheetGroup.code)
                pendingSaveContent = ExportHelper.formatCountry(activeSheetGroup)
                saveLauncher.launch("${safe}_ArminNg.txt")
            },
            onDelete = {
                ScanManager.deleteCountry(activeSheetGroup.code)
                selectedCountryCode = null
            },
        )
    }

    if (activePrivateSub != null) {
        val pinnedIds = remember(state.pinnedNodes) { state.pinnedNodes.map { it.id }.toSet() }
        val activeKey = vpnState.activeNode?.details?.dedupKey()
            ?.takeIf { vpnState.status == VpnStatus.CONNECTED || vpnState.status == VpnStatus.CONNECTING || vpnState.status == VpnStatus.RECONNECTING }
        PrivateSubDetailSheet(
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
            onClearAll = {
                ScanManager.updateSettings { it.copy(splitTunnelPackages = emptySet()) }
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
                if (!backupBusy) {
                    backupDialogMode = null
                    backupPassphrase = ""
                    backupEnvelopeToImport = null
                    backupErrorText = ""
                }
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
                    fontFamily = VazirmatnFontFamily,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.Text(
                        text = if (dialogMode == "export") {
                            if (isFa) "یک رمز برای رمزگذاری بکاپ وارد کنید (برای بازگردانی روی نسخه جدید لازم است)." else "Enter a passphrase to encrypt your backup."
                        } else {
                            if (isFa) "رمز فایل بکاپ را وارد کنید. در صورت خطا، داده‌های فعلی دست‌نخورده می‌مانند." else "Enter the backup passphrase. Existing data stays intact on error."
                        },
                        fontFamily = VazirmatnFontFamily,
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = backupPassphrase,
                        onValueChange = {
                            if (!backupBusy) {
                                backupPassphrase = it
                                backupErrorText = ""
                            }
                        },
                        enabled = !backupBusy,
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        placeholder = {
                            androidx.compose.material3.Text(
                                if (isFa) "رمز عبور" else "Passphrase",
                                fontFamily = VazirmatnFontFamily,
                            )
                        },
                    )
                    if (backupBusy) {
                        WavyIndeterminateProgressIndicator(
                            color = c.accent,
                            trackColor = c.surfaceElevated,
                            strokeWidth = 3.2.dp,
                            wavelength = 22.dp,
                            amplitude = 2.2.dp,
                        )
                    }
                    if (backupErrorText.isNotEmpty()) {
                        androidx.compose.material3.Text(
                            text = backupErrorText,
                            color = c.statusRed,
                            fontFamily = VazirmatnFontFamily,
                        )
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    enabled = !backupBusy,
                    onClick = {
                        val pw = backupPassphrase.trim()
                        if (pw.isEmpty()) {
                            backupErrorText = if (isFa) "رمز عبور نباید خالی باشد." else "Passphrase cannot be empty."
                            return@TextButton
                        }
                        if (dialogMode == "export") {
                            backupBusy = true
                            backupErrorText = ""
                            val payload = ScanManager.buildBackupPayload()
                            scope.launch {
                                val res = withContext(Dispatchers.Default) {
                                    runCatching {
                                        BackupManager.exportEncrypted(
                                            payload = payload,
                                            passphrase = pw,
                                            appVersionCode = BuildConfig.VERSION_CODE,
                                            appVersionName = BuildConfig.VERSION_NAME,
                                        )
                                    }
                                }
                                backupBusy = false
                                res.onSuccess { encrypted ->
                                    pendingSaveContent = encrypted
                                    backupDialogMode = null
                                    backupPassphrase = ""
                                    backupErrorText = ""
                                    saveLauncher.launch("ArminNg_Backup_v${BuildConfig.VERSION_NAME}.ssbackup.txt")
                                }.onFailure { e ->
                                    backupErrorText = e.message ?: "Export failed"
                                }
                            }
                        } else {
                            val env = backupEnvelopeToImport.orEmpty()
                            backupBusy = true
                            backupErrorText = ""
                            scope.launch {
                                val res = withContext(Dispatchers.Default) {
                                    runCatching { BackupManager.importEncrypted(env, pw) }
                                }
                                backupBusy = false
                                res.onSuccess { restored ->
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
                                }.onFailure { err ->
                                    val be = err as? BackupManager.BackupException
                                    backupErrorText = when (be?.error) {
                                        BackupManager.BackupError.EMPTY_PASSPHRASE ->
                                            if (isFa) "رمز عبور نباید خالی باشد." else "Passphrase cannot be empty."
                                        BackupManager.BackupError.WRONG_PASSPHRASE ->
                                            if (isFa) "رمز اشتباه است یا فایل دست‌کاری شده؛ داده‌های فعلی دست‌نخورده باقی ماندند." else "Incorrect passphrase or tampered file; current data unchanged."
                                        BackupManager.BackupError.UNSUPPORTED_NEW_VERSION ->
                                            if (isFa) "این بکاپ متعلق به نسخه جدیدتری از برنامه است؛ ابتدا برنامه را آپدیت کنید." else "This backup is from a newer app version; update first."
                                        BackupManager.BackupError.CORRUPT_FILE ->
                                            if (isFa) "فایل بکاپ خراب یا نامعتبر است؛ داده‌های فعلی دست‌نخورده باقی ماندند." else "Corrupt or invalid backup file; current data unchanged."
                                        null -> err.message ?: "Restore failed"
                                    }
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
                        fontFamily = VazirmatnFontFamily,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    enabled = !backupBusy,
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
                        fontFamily = VazirmatnFontFamily,
                    )
                }
            },
        )
    }
}