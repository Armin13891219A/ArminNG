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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.subscanner.android.core.AppUpdater
import app.subscanner.android.core.ResultsExporter
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.scan.ScanManager
import app.subscanner.android.ui.ExportHelper
import app.subscanner.android.ui.components.AppTab
import app.subscanner.android.ui.components.BottomNavBar
import app.subscanner.android.ui.components.enumSaver
import app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator
import app.subscanner.android.ui.screens.ConfigsScreen
import app.subscanner.android.ui.screens.CountryDetailSheet
import app.subscanner.android.ui.screens.FirefoxSheet
import app.subscanner.android.ui.screens.FirefoxSheetTab
import app.subscanner.android.ui.screens.HomeScreen
import app.subscanner.android.ui.screens.LogsScreen
import app.subscanner.android.ui.screens.QrScanScreen
import app.subscanner.android.ui.screens.SettingsScreen
import app.subscanner.android.ui.screens.TelegramScreen
import app.subscanner.android.ui.screens.SplitTunnelSheet
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.SubScannerTheme
import app.subscanner.android.vpn.VpnManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Notification extra: open the Telegram tab. */
const val EXTRA_OPEN_TELEGRAM = "app.subscanner.android.extra.OPEN_TELEGRAM"

/** Widget extra: "timeline" or "channel:<name>" inside Telegram tab. */
const val EXTRA_TELEGRAM_OPEN = "app.subscanner.android.extra.TELEGRAM_OPEN"

class MainActivity : ComponentActivity() {
    private val pendingOpenTxtUri = mutableStateOf<Uri?>(null)
    private val pendingSharedText = mutableStateOf<String?>(null)
    private val pendingOpenTelegram = mutableStateOf(false)

    companion object {
        /** Set only while an activity recreation is a configuration change. */
        @Volatile
        private var suppressNextEntryScanForConfigChange = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Drop retained saved state when the app version changed. Android
        // keeps the task + savedInstanceState bundle across an in-app
        // update, and bundles written by older (R8-obfuscated) builds can
        // crash unparcelling on launch. Same-version rotation and
        // process-death restore are unaffected.
        val prefs = getSharedPreferences("subscanner_prefs", MODE_PRIVATE)
        val lastSeenVersion = prefs.getInt("last_seen_version_code", -1)
        val versionChanged = lastSeenVersion != BuildConfig.VERSION_CODE
        if (versionChanged) {
            prefs.edit().putInt("last_seen_version_code", BuildConfig.VERSION_CODE).apply()
        }
        val effectiveSavedState = if (versionChanged) null else savedInstanceState
        super.onCreate(effectiveSavedState)
        enableEdgeToEdge()
        pendingOpenTelegram.value =
            intent?.getBooleanExtra(EXTRA_OPEN_TELEGRAM, false) == true
        intent?.getStringExtra(EXTRA_TELEGRAM_OPEN)?.let {
            app.subscanner.android.core.TelegramFeedRepository
                .pendingWidgetOpen = it
        }
        if (effectiveSavedState == null) {
            pendingOpenTxtUri.value = extractIncomingTxtUri(intent)
            if (pendingOpenTxtUri.value == null) {
                pendingSharedText.value = extractIncomingSharedText(intent)
            }
        }
        // Warm the Telegram feed (daemon + resolver scan) in the
        // background so the tab is ready when opened. Silent, and
        // delayed so it never competes with first composition.
        val appCtx = applicationContext
        Thread {
            Thread.sleep(1_500)
            app.subscanner.android.core.TelegramFeedRepository.warmUp(appCtx)
        }.apply { isDaemon = true; name = "feed-warmup" }.start()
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
                    openTelegramRequested = pendingOpenTelegram.value,
                    onConsumeOpenTelegram = { pendingOpenTelegram.value = false },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.subscanner.android.core.TelegramFeedRepository.setAppForeground(true)
        if (suppressNextEntryScanForConfigChange) {
            // Rotation/config recreation is not a new app entry.
            suppressNextEntryScanForConfigChange = false
        } else {
            // Cold start and every process-alive return to the app:
            // refresh subs immediately and scan for newly added configs.
            ScanManager.autoStartOnLaunch(applicationContext)
        }
    }

    override fun onStop() {
        if (isChangingConfigurations) {
            suppressNextEntryScanForConfigChange = true
        }
        app.subscanner.android.core.TelegramFeedRepository.setAppForeground(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_TELEGRAM, false)) {
            pendingOpenTelegram.value = true
        }
        intent.getStringExtra(EXTRA_TELEGRAM_OPEN)?.let {
            app.subscanner.android.core.TelegramFeedRepository
                .pendingWidgetOpen = it
        }
        val uri = extractIncomingTxtUri(intent)
        if (uri != null) {
            pendingOpenTxtUri.value = uri
        } else {
            extractIncomingSharedText(intent)?.let { text ->
                pendingSharedText.value = text
            }
        }
    }

    /** Plain-text share (ACTION_SEND + EXTRA_TEXT, no stream attached). */
    private fun extractIncomingSharedText(intent: Intent?): String? {
        if (intent == null || intent.action != Intent.ACTION_SEND) return null
        return intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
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
    incomingSharedText: String?,
    onConsumeIncomingSharedText: () -> Unit,
    openTelegramRequested: Boolean,
    onConsumeOpenTelegram: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val reducedMotion = LocalReducedMotion.current
    val state by ScanManager.state.collectAsStateWithLifecycle()
    val updateState by AppUpdater.state.collectAsStateWithLifecycle()
    val vpnState by VpnManager.state.collectAsStateWithLifecycle()
    val fxState by app.subscanner.android.firefox.FirefoxCoreManager.state.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable(stateSaver = enumSaver(AppTab.HOME)) { mutableStateOf(AppTab.HOME) }
    LaunchedEffect(openTelegramRequested) {
        if (openTelegramRequested) {
            currentTab = AppTab.TELEGRAM
            onConsumeOpenTelegram()
        }
    }
    var selectedCountryCode by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSaveContent by remember { mutableStateOf<String?>(null) }
    var splitTunnelOpen by rememberSaveable { mutableStateOf(false) }
    var firefoxSheetOpen by rememberSaveable { mutableStateOf(false) }
    var firefoxSheetTab by rememberSaveable(stateSaver = enumSaver(FirefoxSheetTab.ACCOUNTS)) { mutableStateOf(FirefoxSheetTab.ACCOUNTS) }
    var pendingVpnNode by remember { mutableStateOf<VerifiedNode?>(null) }
    var pendingAutoBest by remember { mutableStateOf(false) }
    var backupDialogMode by rememberSaveable { mutableStateOf<String?>(null) } // "export" or "import"
    var backupPassphrase by remember { mutableStateOf("") }
    var backupPassphraseConfirm by remember { mutableStateOf("") }
    var backupBusy by remember { mutableStateOf(false) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingImportText by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var backupEnvelopeToImport by remember { mutableStateOf<String?>(null) }
    var backupErrorText by remember { mutableStateOf("") }
    var qrScanOpen by rememberSaveable { mutableStateOf(false) }
    // Logs moved out of the bottom nav (Telegram took its slot); they
    // open full-screen from the terminal icon in the Settings header.
    var logsOpen by rememberSaveable { mutableStateOf(false) }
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
        val autoBest = pendingAutoBest
        pendingAutoBest = false
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            if (autoBest) {
                app.subscanner.android.vpn.AutoBestManager.start(context)
            } else if (node != null) {
                VpnManager.startVpn(context, node)
            }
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
        ScanManager.autoStartOnLaunch(context)
        launch {
            app.subscanner.android.firefox.FirefoxCoreManager.autoPingOnLaunch(context)
        }
    }

    fun unsupportedImportText(
        kind: app.subscanner.android.core.ImportKind,
        reason: String,
    ): String = when {
        !isFa -> s.importUnsupportedToast(reason)
        kind == app.subscanner.android.core.ImportKind.WIREGUARD_CONF ->
            "پروفایل WireGuard ‏(.conf) پشتیبانی نمی‌شود (پشتیبانی: VLESS، VMess، Trojan، Shadowsocks، Hysteria2)"
        kind == app.subscanner.android.core.ImportKind.OPENVPN_PROFILE ->
            "پروفایل OpenVPN ‏(.ovpn) پشتیبانی نمی‌شود (پشتیبانی: VLESS، VMess، Trojan، Shadowsocks، Hysteria2)"
        else -> s.importUnsupportedToast(reason)
    }

    fun showFileImportToast(outcome: app.subscanner.android.scan.FileImportOutcome) {
        val imported = outcome.source
        when {
            imported != null -> Toast.makeText(
                context,
                s.txtImportedToast(imported.fileName, imported.configCount),
                Toast.LENGTH_SHORT,
            ).show()
            outcome.subscriptionCount > 0 -> Toast.makeText(
                context,
                if (isFa) {
                    "در حال دریافت ${outcome.subscriptionCount} ساب..."
                } else {
                    "Importing ${outcome.subscriptionCount} subscription(s)..."
                },
                Toast.LENGTH_SHORT,
            ).show()
            outcome.unsupportedReason != null -> Toast.makeText(
                context,
                unsupportedImportText(outcome.kind, outcome.unsupportedReason),
                Toast.LENGTH_LONG,
            ).show()
            else -> Toast.makeText(context, s.txtInvalidToast, Toast.LENGTH_SHORT).show()
        }
    }

    // External "Open with -> ArminNg" / Share: wait for explicit user confirmation.
    LaunchedEffect(incomingTxtUri) {
        val uri = incomingTxtUri ?: return@LaunchedEffect
        onConsumeIncomingTxtUri()
        pendingImportUri = uri
    }
    LaunchedEffect(incomingSharedText) {
        val text = incomingSharedText ?: return@LaunchedEffect
        onConsumeIncomingSharedText()
        pendingImportText = text
    }

    // SAF save-as launcher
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
                if (ok) Toast.makeText(context, s.savedToast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val importTxtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            ScanManager.importTextFile(context, uri) { outcome -> showFileImportToast(outcome) }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val maxBytes = 16 * 1024 * 1024
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(16 * 1024)
                            var total = 0
                            while (true) {
                                val read = input.read(buf, 0, minOf(buf.size, maxBytes + 1 - total))
                                if (read <= 0) break
                                total += read
                                if (total > maxBytes) return@use null
                                out.write(buf, 0, read)
                            }
                            out.toString(Charsets.UTF_8.name())
                        }
                    }.getOrNull()
                }
                if (result.isNullOrBlank()) {
                    Toast.makeText(
                        context,
                        if (isFa) {
                            "فایل بکاپ خوانده نشد یا بیش از حد بزرگ است (حداکثر ۱۶ مگابایت)."
                        } else {
                            "Could not read backup file, or it is too large (16MB max)."
                        },
                        Toast.LENGTH_LONG,
                    ).show()
                } else {
                    backupEnvelopeToImport = result
                    backupPassphrase = ""
                    backupPassphraseConfirm = ""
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

    // Keep open bottom sheet synced with live scan results and survive rotation
    val activeSheetGroup = selectedCountryCode?.let { code ->
        state.mergedCountries().firstOrNull { it.code == code }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .statusBarsPadding(),
    ) {
        Crossfade(
            targetState = currentTab,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 240, easing = FastOutSlowInEasing),
            modifier = Modifier.fillMaxSize(),
            label = "tabFade",
        ) { tab ->
            when (tab) {
                AppTab.HOME -> HomeScreen(
                    state = state,
                    vpnState = vpnState,
                    fxState = fxState,
                    onSwitchEngine = { engine ->
                        val isActive = vpnState.status == VpnStatus.CONNECTED ||
                            vpnState.status == VpnStatus.CONNECTING ||
                            vpnState.status == VpnStatus.RECONNECTING
                        if (isActive &&
                            engine == app.subscanner.android.core.VpnEngine.FIREFOX &&
                            !fxState.hasAccount
                        ) {
                            firefoxSheetTab = FirefoxSheetTab.ACCOUNTS
                            firefoxSheetOpen = true
                        } else if (!VpnManager.switchEngine(context, engine)) {
                            Toast.makeText(context, s.noNodeToConnect, Toast.LENGTH_SHORT).show()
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
                    onAutoBest = {
                        app.subscanner.android.vpn.AutoBestManager.start(context) {
                            val prep = VpnManager.prepareVpnIntent(context)
                            if (prep != null) {
                                pendingAutoBest = true
                                vpnPermLauncher.launch(prep)
                            }
                        }
                    },
                    onCancelAutoBest = {
                        app.subscanner.android.vpn.AutoBestManager.cancel(context)
                    },
                    onSpeedTest = {
                        val phase = vpnState.speedPhase
                        if (phase == app.subscanner.android.core.SpeedTestPhase.DOWNLOADING ||
                            phase == app.subscanner.android.core.SpeedTestPhase.UPLOADING
                        ) {
                            VpnManager.cancelSpeedTest(context)
                        } else {
                            VpnManager.runSpeedTest(context)
                        }
                    },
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
                    onOpenCountries = { currentTab = AppTab.CONFIGS },
                    onSelectCountry = { selectedCountryCode = it.code },
                )
                AppTab.CONFIGS -> ConfigsScreen(
                    state = state,
                    pinnedIds = state.pinnedNodes.map { it.id }.toSet(),
                    activeNodeKey = vpnState.activeNode?.details?.dedupKey()
                        ?.takeIf { vpnState.status == VpnStatus.CONNECTED || vpnState.status == VpnStatus.CONNECTING || vpnState.status == VpnStatus.RECONNECTING },
                    onSelectCountry = { selectedCountryCode = it.code },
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
                        ScanManager.removePrivateSub(id)
                    },
                    onProbePrivateSub = { id ->
                        ScanManager.probePrivateSubConfigs(id) { ok, total ->
                            Toast.makeText(context, s.scanPinnedDoneToast(ok, total), Toast.LENGTH_SHORT).show()
                        }
                    },
                    onConnectNode = { node -> requestConnectVpn(node) },
                    onTogglePinNode = { node ->
                        val added = ScanManager.togglePinNode(node)
                        Toast.makeText(context, if (added) s.pinSavedToast else s.pinRemovedToast, Toast.LENGTH_SHORT).show()
                    },
                    onCopyRaw = { rawCfg ->
                        ExportHelper.copyText(context, "config", rawCfg)
                        Toast.makeText(context, s.copiedToast, Toast.LENGTH_SHORT).show()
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
                                val tx = line.trim()
                                app.subscanner.android.core.SubParser.SUPPORTED_SCHEMES.any { tx.startsWith(it, ignoreCase = true) }
                            }
                            .joinToString("\n")
                        val subUrls = if (rawConfigs.isEmpty()) {
                            app.subscanner.android.core.SubParser.extractSubscriptionUrls(raw)
                        } else {
                            app.subscanner.android.core.SubParser.extractSubscriptionUrls(nonConfigText)
                        }
                        if (rawConfigs.isNotEmpty()) {
                            val subName = if (isFa) "ساب چسبانده‌شده" else "Pasted configs"
                            ScanManager.addPastedConfigsAsSub(subName, raw) { created ->
                                if (created != null) {
                                    Toast.makeText(
                                        context,
                                        if (isFa) {
                                            "ساب «${created.displayName}» اضافه شد (${created.configCount} کانفیگ) · ${s.probingPing}"
                                        } else {
                                            "Sub «${created.displayName}» added (${created.configCount} configs) · ${s.probingPing}"
                                        },
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    Toast.makeText(context, s.pasteConfigInvalid, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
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
                            if (rawConfigs.isEmpty()) {
                                Toast.makeText(
                                    context,
                                    if (isFa) "در حال دریافت ${subUrls.size} ساب..." else "Importing ${subUrls.size} subscription(s)...",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                        if (rawConfigs.isEmpty() && subUrls.isEmpty()) {
                            Toast.makeText(context, s.pasteConfigInvalid, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onRenamePrivateSub = ScanManager::renamePrivateSub,
                    onRenameImportedFile = ScanManager::renameImportedFile,
                    onImportTxt = {
                        importTxtLauncher.launch(
                            arrayOf(
                                "text/plain",
                                "text/*",
                                "application/json",
                                "application/yaml",
                                "application/x-yaml",
                                "text/yaml",
                                "application/octet-stream",
                                "*/*",
                            ),
                        )
                    },
                    onScanQr = { qrScanOpen = true },
                    onRemoveImportedFile = ScanManager::removeImportedFile,
                    onDeletePastedConfig = { raw ->
                        ScanManager.removePastedConfig(raw)
                        Toast.makeText(context, s.configs.configDeleted, Toast.LENGTH_SHORT).show()
                    },
                    onProbeImportedFile = { id ->
                        ScanManager.probeImportedFileConfigs(id) { ok, total ->
                            Toast.makeText(context, s.scanPinnedDoneToast(ok, total), Toast.LENGTH_SHORT).show()
                        }
                    },
                    onScanNow = {
                        if (!state.isRunning) ScanManager.startScan(context)
                    },
                )
                AppTab.TELEGRAM -> TelegramScreen(
                    language = state.settings.language,
                )
                AppTab.SETTINGS -> if (logsOpen) {
                    androidx.activity.compose.BackHandler { logsOpen = false }
                    LogsScreen(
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
                                "ArminNg_BugReport_${BuildConfig.VERSION_NAME}.txt",
                                sanitized,
                                if (isFa) "گزارش باگ پاک‌سازی‌شده" else "Sanitized bug report",
                            )
                        },
                        onClearLogs = ScanManager::clearLogsOnly,
                        onBack = { logsOpen = false },
                    )
                } else SettingsScreen(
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
                    onDownloadFullUpdate = {
                        AppUpdater.downloadAndInstall(context, allowFullFallback = true)
                    },
                    onOpenReleasesPage = {
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdater.RELEASES_URL))
                            context.startActivity(intent)
                        }
                    },
                    onExportBackup = {
                        backupPassphrase = ""
                        backupPassphraseConfirm = ""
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
                    onOpenLogs = { logsOpen = true },
                )
            }
        }

        // Layer 2: Floating sleek bottom navigation dock
        Box(modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter)) {
            BottomNavBar(
                current = currentTab,
                onSelect = {
                    if (it != AppTab.SETTINGS) logsOpen = false
                    currentTab = it
                },
            )
        }
    }

    if (qrScanOpen) {
        QrScanScreen(
            onResult = { raw ->
                qrScanOpen = false
                val subName = if (isFa) "ساب QR" else "QR configs"
                ScanManager.importRawText(subName, raw) { outcome ->
                    when {
                        outcome.configCount > 0 -> Toast.makeText(
                            context,
                            s.qrImportedToast(outcome.configCount),
                            Toast.LENGTH_SHORT,
                        ).show()
                        outcome.subscriptionCount > 0 -> Toast.makeText(
                            context,
                            if (isFa) {
                                "در حال دریافت ${outcome.subscriptionCount} ساب..."
                            } else {
                                "Importing ${outcome.subscriptionCount} subscription(s)..."
                            },
                            Toast.LENGTH_SHORT,
                        ).show()
                        outcome.unsupportedReason != null -> Toast.makeText(
                            context,
                            unsupportedImportText(outcome.kind, outcome.unsupportedReason),
                            Toast.LENGTH_LONG,
                        ).show()
                        else -> Toast.makeText(context, s.qrInvalidToast, Toast.LENGTH_LONG).show()
                    }
                }
            },
            onClose = { qrScanOpen = false },
        )
    }

    if (activeSheetGroup != null) {
        val pinnedIds = remember(state.pinnedNodes) { state.pinnedNodes.map { it.id }.toSet() }
        val activeKey = vpnState.activeNode?.details?.dedupKey()
            ?.takeIf { vpnState.status == VpnStatus.CONNECTED || vpnState.status == VpnStatus.CONNECTING || vpnState.status == VpnStatus.RECONNECTING }
        CountryDetailSheet(
            group = activeSheetGroup,
            sourceTags = state.sourceTagsByNodeKey(),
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

    // Confirmation for drive-by VIEW/SEND imports (file or shared text).
    if (pendingImportUri != null || pendingImportText != null) {
        val sharedText = pendingImportText
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                pendingImportUri = null
                pendingImportText = null
            },
            containerColor = c.sheetSurface,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = {
                androidx.compose.material3.Text(
                    text = if (isFa) "وارد کردن از برنامه دیگر؟" else "Import from another app?",
                    fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                )
            },
            text = {
                androidx.compose.material3.Text(
                    text = when {
                        isFa && sharedText != null ->
                            "متن اشتراک‌گذاری‌شده (${sharedText.length} نویسه) ممکن است کانفیگ یا لینک ساب داشته باشد و ساب‌ها دریافت می‌شوند. وارد شود؟"
                        isFa ->
                            "این فایل ممکن است کانفیگ یا لینک ساب داشته باشد و ساب‌ها دریافت می‌شوند. وارد شود؟"
                        sharedText != null ->
                            "The shared text (${sharedText.length} characters) may contain configs or subscription links, which will be fetched. Import it?"
                        else ->
                            "This file may contain configs or subscription links, which will be fetched. Import it?"
                    },
                    fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val uri = pendingImportUri
                        val text = pendingImportText
                        pendingImportUri = null
                        pendingImportText = null
                        currentTab = AppTab.CONFIGS
                        when {
                            uri != null -> ScanManager.importTextFile(context, uri) { outcome ->
                                showFileImportToast(outcome)
                            }
                            text != null -> {
                                if (text.length > 2_000_000) {
                                    Toast.makeText(
                                        context,
                                        if (isFa) "متن اشتراک‌گذاری‌شده بیش از حد بزرگ است." else "Shared text is too large.",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                } else {
                                    val subName = if (isFa) "ساب اشتراک‌گذاری‌شده" else "Shared configs"
                                    ScanManager.importRawText(subName, text) { outcome ->
                                        when {
                                            outcome.configCount > 0 -> Toast.makeText(
                                                context,
                                                s.qrImportedToast(outcome.configCount),
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                            outcome.subscriptionCount > 0 -> Toast.makeText(
                                                context,
                                                if (isFa) {
                                                    "در حال دریافت ${outcome.subscriptionCount} ساب..."
                                                } else {
                                                    "Importing ${outcome.subscriptionCount} subscription(s)..."
                                                },
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                            outcome.unsupportedReason != null -> Toast.makeText(
                                                context,
                                                unsupportedImportText(outcome.kind, outcome.unsupportedReason),
                                                Toast.LENGTH_LONG,
                                            ).show()
                                            else -> Toast.makeText(
                                                context, s.txtInvalidToast, Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                }
                            }
                        }
                    },
                ) {
                    androidx.compose.material3.Text(
                        if (isFa) "وارد کن" else "Import",
                        color = c.accent,
                        fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        pendingImportUri = null
                        pendingImportText = null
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

    val dialogMode = backupDialogMode
    if (dialogMode != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                if (!backupBusy) {
                    backupDialogMode = null
                    backupPassphrase = ""
                    backupPassphraseConfirm = ""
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
                    fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                )
            },
            text = {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.Text(
                        text = if (dialogMode == "export") {
                            if (isFa) "یک رمز حداقل ۸ نویسه‌ای برای رمزگذاری بکاپ وارد کنید (برای بازگردانی روی نسخه جدید لازم است)." else "Enter a passphrase of at least 8 characters to encrypt your backup."
                        } else {
                            if (isFa) "رمز فایل بکاپ را وارد کنید. در صورت خطا، داده‌های فعلی دست‌نخورده می‌مانند." else "Enter the backup passphrase. Existing data stays intact on error."
                        },
                        fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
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
                                fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                            )
                        },
                    )
                    if (dialogMode == "export") {
                        androidx.compose.material3.OutlinedTextField(
                            value = backupPassphraseConfirm,
                            onValueChange = {
                                if (!backupBusy) {
                                    backupPassphraseConfirm = it
                                    backupErrorText = ""
                                }
                            },
                            enabled = !backupBusy,
                            singleLine = true,
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            placeholder = {
                                androidx.compose.material3.Text(
                                    if (isFa) "تکرار رمز عبور" else "Repeat passphrase",
                                    fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                                )
                            },
                        )
                    }
                    if (backupBusy) {
                        WavyIndeterminateProgressIndicator(
                            color = c.accent,
                            trackColor = c.surfaceElevated,
                            strokeWidth = 3.2.dp,
                            wavelength = 22.dp,
                            amplitude = 2.2.dp,
                        )
                    }
                    AnimatedVisibility(
                        visible = backupErrorText.isNotEmpty(),
                        enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
                        exit = shrinkVertically(tween(170, easing = FastOutSlowInEasing)) + fadeOut(tween(140)),
                    ) {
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
                    enabled = !backupBusy,
                    onClick = {
                        val pw = backupPassphrase.trim()
                        if (pw.isEmpty()) {
                            backupErrorText = if (isFa) "رمز عبور نباید خالی باشد." else "Passphrase cannot be empty."
                            return@TextButton
                        }
                        if (dialogMode == "export") {
                            if (pw.length < 8) {
                                backupErrorText = if (isFa) {
                                    "رمز عبور باید حداقل ۸ نویسه باشد."
                                } else {
                                    "Passphrase must be at least 8 characters."
                                }
                                return@TextButton
                            }
                            if (pw != backupPassphraseConfirm.trim()) {
                                backupErrorText = if (isFa) {
                                    "رمز عبور و تکرار آن یکسان نیستند."
                                } else {
                                    "Passphrases do not match."
                                }
                                return@TextButton
                            }
                            backupBusy = true
                            scope.launch {
                                val encrypted = withContext(Dispatchers.Default) {
                                    runCatching {
                                        app.subscanner.android.core.BackupManager.exportEncrypted(
                                            payload = ScanManager.buildBackupPayload(),
                                            passphrase = pw,
                                            appVersionCode = BuildConfig.VERSION_CODE,
                                            appVersionName = BuildConfig.VERSION_NAME,
                                        )
                                    }
                                }
                                backupBusy = false
                                encrypted.onSuccess { text ->
                                    pendingSaveContent = text
                                    backupDialogMode = null
                                    backupPassphrase = ""
                                    backupPassphraseConfirm = ""
                                    backupErrorText = ""
                                    saveLauncher.launch(
                                        "ArminNg_Backup_v${BuildConfig.VERSION_NAME}.ssbackup.txt",
                                    )
                                }.onFailure { e ->
                                    backupErrorText = e.message ?: "Export failed"
                                }
                            }
                        } else {
                            val env = backupEnvelopeToImport.orEmpty()
                            backupBusy = true
                            scope.launch {
                                val restored = withContext(Dispatchers.Default) {
                                    runCatching {
                                        app.subscanner.android.core.BackupManager.importEncrypted(env, pw)
                                    }
                                }
                                backupBusy = false
                                restored.onSuccess { payload ->
                                    ScanManager.applyBackupPayload(payload)
                                    backupDialogMode = null
                                    backupPassphrase = ""
                                    backupPassphraseConfirm = ""
                                    backupEnvelopeToImport = null
                                    backupErrorText = ""
                                    Toast.makeText(
                                        context,
                                        if (isFa) {
                                            "بکاپ بازیابی شد (${payload.pinnedNodes.size} پین، ${payload.privateSubs.size} ساب خصوصی)"
                                        } else {
                                            "Restored (${payload.pinnedNodes.size} pinned, ${payload.privateSubs.size} subs)"
                                        },
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }.onFailure { e ->
                                    backupErrorText = when (
                                        (e as? app.subscanner.android.core.BackupManager.BackupException)?.error
                                    ) {
                                        app.subscanner.android.core.BackupManager.BackupError.EMPTY_PASSPHRASE ->
                                            if (isFa) "رمز عبور نباید خالی باشد." else "Passphrase cannot be empty."
                                        app.subscanner.android.core.BackupManager.BackupError.WRONG_PASSPHRASE ->
                                            if (isFa) "رمز اشتباه است یا فایل دست‌کاری شده؛ داده‌های فعلی دست‌نخورده باقی ماندند." else "Incorrect passphrase or tampered file; current data unchanged."
                                        app.subscanner.android.core.BackupManager.BackupError.UNSUPPORTED_NEW_VERSION ->
                                            if (isFa) "این بکاپ متعلق به نسخه جدیدتری از برنامه است؛ ابتدا برنامه را آپدیت کنید." else "This backup is from a newer app version; update first."
                                        else ->
                                            if (isFa) "فایل بکاپ خراب یا نامعتبر است؛ داده‌های فعلی دست‌نخورده باقی ماندند." else "Corrupt or invalid backup file; current data unchanged."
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
                        fontFamily = app.subscanner.android.ui.theme.VazirmatnFontFamily,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    enabled = !backupBusy,
                    onClick = {
                        backupDialogMode = null
                        backupPassphrase = ""
                        backupPassphraseConfirm = ""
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