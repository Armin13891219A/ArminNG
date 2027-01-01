package app.subscanner.android.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.subscanner.android.core.LogLevel
import app.subscanner.android.firefox.FirefoxAccount
import app.subscanner.android.firefox.FirefoxCoreManager
import app.subscanner.android.firefox.FirefoxLocation
import app.subscanner.android.firefox.FirefoxSignInState
import app.subscanner.android.firefox.FirefoxUiState
import app.subscanner.android.scan.ScanManager
import app.subscanner.android.ui.components.CheckIcon
import app.subscanner.android.ui.components.CloseIcon
import app.subscanner.android.ui.components.EyeIcon
import app.subscanner.android.ui.components.EyeOffIcon
import app.subscanner.android.ui.components.MachinedCard
import app.subscanner.android.ui.components.PrimaryPillButton
import app.subscanner.android.ui.components.RefreshIcon
import app.subscanner.android.ui.components.SlidingGlassSegmentedControl
import app.subscanner.android.ui.components.TrashIcon
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

enum class FirefoxSheetTab { ACCOUNTS, SERVERS }
private enum class FirefoxLoginMode { BROWSER, DIRECT }

private fun isTrustedFxaOrigin(rawUrl: String?): Boolean {
    if (rawUrl.isNullOrBlank()) return false
    val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase() ?: return false
    return host == "accounts.firefox.com" || host.endsWith(".accounts.firefox.com")
}

private fun isAllowedAuthNavigationUrl(rawUrl: String?): Boolean {
    if (rawUrl.isNullOrBlank()) return false
    val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase() ?: return false
    return host == "accounts.firefox.com" ||
        host.endsWith(".accounts.firefox.com") ||
        host == "firefox.com" ||
        host.endsWith(".firefox.com") ||
        host == "mozilla.org" ||
        host.endsWith(".mozilla.org") ||
        host == "mozilla.net" ||
        host.endsWith(".mozilla.net") ||
        host == "challenges.cloudflare.com" ||
        host == "www.google.com" ||
        host == "www.gstatic.com" ||
        host == "recaptcha.net" ||
        host.endsWith(".recaptcha.net") ||
        host == "hcaptcha.com" ||
        host.endsWith(".hcaptcha.com")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FirefoxSheet(
    fxState: FirefoxUiState,
    initialTab: FirefoxSheetTab = FirefoxSheetTab.ACCOUNTS,
    onDismiss: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val reducedMotion = LocalReducedMotion.current
    var closing by remember { mutableStateOf(false) }

    fun closeAnimated() {
        if (closing) return
        closing = true
        if (reducedMotion) onDismiss()
        else scope.launch { try { sheetState.hide() } finally { onDismiss() } }
    }
    fun closeAfterSelectionFeedback() {
        if (reducedMotion) closeAnimated()
        else scope.launch { delay(180L); closeAnimated() }
    }

    val isFa = LocalLayoutDirection.current == LayoutDirection.Rtl
    var tab by rememberSaveable(stateSaver = app.subscanner.android.ui.components.enumSaver(initialTab)) { mutableStateOf(initialTab) }
    var loginMode by rememberSaveable(stateSaver = app.subscanner.android.ui.components.enumSaver(FirefoxLoginMode.BROWSER)) { mutableStateOf(FirefoxLoginMode.BROWSER) }
    var showBrowserDialog by remember { mutableStateOf(false) }

    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var verifyCode by remember { mutableStateOf("") }
    var signInState by remember { mutableStateOf<FirefoxSignInState?>(null) }
    var busy by remember { mutableStateOf(false) }
    var accountBusyId by remember { mutableStateOf<String?>(null) }
    var accountToRemove by remember { mutableStateOf<FirefoxAccount?>(null) }
    var statusMsg by remember { mutableStateOf("") }
    var pingErrorMsg by remember { mutableStateOf("") }
    var browserStatus by remember { mutableStateOf("") }
    var browserError by remember { mutableStateOf("") }

    fun bootCore() {
        scope.launch {
            busy = true
            val ok = FirefoxCoreManager.ensureRunning(ctx)
            if (ok) {
                FirefoxCoreManager.refreshStatusAndAccounts()
                FirefoxCoreManager.loadLocations()
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) { bootCore() }

    LaunchedEffect(signInState?.id, signInState?.isFinished) {
        val active = signInState ?: return@LaunchedEffect
        if (active.isFinished) return@LaunchedEffect
        while (true) {
            delay(1000L)
            val polled = FirefoxCoreManager.pollSignIn(active.id).getOrNull() ?: continue
            signInState = polled
            if (polled.step == "done") {
                FirefoxCoreManager.refreshStatusAndAccounts()
                FirefoxCoreManager.loadLocations()
                showBrowserDialog = false
                browserStatus = ""
                browserError = ""
                password = ""
                verifyCode = ""
                statusMsg = ""
                ScanManager.logExternal("Firefox account added successfully", LogLevel.OK)
                Toast.makeText(ctx, s.firefox.signInSuccess, Toast.LENGTH_SHORT).show()
                break
            } else if (polled.isFinished) {
                val err = polled.error.ifBlank { polled.message }
                statusMsg = FirefoxCoreManager.friendlyFirefoxError(err, isFa)
                browserError = FirefoxCoreManager.friendlyFirefoxError(err, isFa)
                browserStatus = ""
                ScanManager.logExternal("Firefox sign-in ended: ${polled.step} · $err", LogLevel.ERR)
                showBrowserDialog = false
                break
            } else if (showBrowserDialog) {
                browserStatus = s.firefox.waitingConfirm
            }
        }
    }

    val isOnline = fxState.hasAccount && fxState.coreReady
    val statusBadgeText = when {
        busy || (!fxState.coreReady && fxState.coreError.isEmpty()) -> "…"
        isOnline -> s.firefox.onlineBadge
        fxState.coreReady -> s.firefox.offlineBadge
        else -> "ERR"
    }
    val statusBadgeColor by animateColorAsState(
        targetValue = when {
            busy || (!fxState.coreReady && fxState.coreError.isEmpty()) -> c.signalAmber
            isOnline -> c.statusGreen
            fxState.coreReady -> c.accent
            else -> c.statusRed
        },
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "firefoxStatusColor",
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.sheetSurface,
        contentColor = c.inkPrimary,
        scrimColor = Color.Black.copy(alpha = if (c.isDark) 0.72f else 0.45f),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Surface(
                        modifier = Modifier.size(42.dp),
                        shape = RoundedCornerShape(13.dp),
                        color = c.surfaceElevated,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "Fx",
                                color = c.inkPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = s.firefox.accountTitle,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(statusBadgeColor),
                            )
                            Text(
                                text = if (fxState.coreReady && fxState.locations.isNotEmpty()) {
                                    "$statusBadgeText · ${s.firefox.serversCount(fxState.locations.size)}"
                                } else {
                                    statusBadgeText
                                },
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
                Surface(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable { closeAnimated() },
                    shape = CircleShape,
                    color = c.surfaceElevated,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        CloseIcon(color = c.inkSecondary, size = 14.dp)
                    }
                }
            }

            SlidingGlassSegmentedControl(
                options = listOf(
                    FirefoxSheetTab.ACCOUNTS to s.firefox.tabAccounts,
                    FirefoxSheetTab.SERVERS to s.firefox.tabServers,
                ),
                selected = tab,
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
                height = 40.dp,
                fontSize = 12.5.sp,
            )

            AnimatedVisibility(
                visible = (busy || (!fxState.coreReady && fxState.coreError.isEmpty())),
                enter = expandVertically(tween(if (reducedMotion) 0 else 240, easing = FastOutSlowInEasing)) + fadeIn(tween(if (reducedMotion) 0 else 200)),
                exit = shrinkVertically(tween(if (reducedMotion) 0 else 200, easing = FastOutSlowInEasing)) + fadeOut(tween(if (reducedMotion) 0 else 150)),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = c.surface,
                    border = BorderStroke(1.dp, c.hairline),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = s.firefox.starting,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator(
                                color = c.accent,
                                trackColor = c.surfaceElevated,
                                strokeWidth = 3.6.dp,
                                wavelength = 24.dp,
                                amplitude = 2.6.dp,
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = fxState.coreError.isNotEmpty(),
                enter = expandVertically(tween(if (reducedMotion) 0 else 240, easing = FastOutSlowInEasing)) + fadeIn(tween(if (reducedMotion) 0 else 200)),
                exit = shrinkVertically(tween(if (reducedMotion) 0 else 200, easing = FastOutSlowInEasing)) + fadeOut(tween(if (reducedMotion) 0 else 150)),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = c.statusRed.copy(alpha = if (c.isDark) 0.12f else 0.08f),
                    border = BorderStroke(1.dp, c.statusRed.copy(alpha = 0.4f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = FirefoxCoreManager.friendlyFirefoxError(fxState.coreError, isFa),
                            color = c.statusRed,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f).padding(end = 10.dp),
                        )
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .clickable { bootCore() },
                            shape = RoundedCornerShape(9.dp),
                            color = c.surfaceElevated,
                            border = BorderStroke(1.dp, c.hairline),
                        ) {
                            Text(
                                text = s.firefox.retryBtn,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val dir = if (targetState == FirefoxSheetTab.SERVERS) 1 else -1
                    (fadeIn(tween(if (reducedMotion) 0 else 220, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(tween(if (reducedMotion) 0 else 260, easing = FastOutSlowInEasing)) { dir * it / 10 }) togetherWith
                        (fadeOut(tween(if (reducedMotion) 0 else 160)) +
                            slideOutHorizontally(tween(if (reducedMotion) 0 else 220, easing = FastOutSlowInEasing)) { -dir * it / 10 }) using
                        SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 0.9f, stiffness = 320f) }
                },
                label = "firefoxTabContent",
            ) { currentTab ->
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (currentTab == FirefoxSheetTab.ACCOUNTS) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 240.dp, max = 430.dp),
                            contentPadding = PaddingValues(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (fxState.accounts.isNotEmpty()) {
                                items(fxState.accounts, key = { it.id }) { acc ->
                                    Box(modifier = Modifier.animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140))) {
                                        FirefoxAccountCard(
                                            account = acc,
                                            isBusy = accountBusyId != null,
                                            isThisBusy = accountBusyId == acc.id,
                                            onActivate = {
                                                if (accountBusyId != null) return@FirefoxAccountCard
                                                scope.launch {
                                                    accountBusyId = acc.id
                                                    statusMsg = ""
                                                    try {
                                                        FirefoxCoreManager.activateAccount(acc.id)
                                                            .onSuccess {
                                                                Toast.makeText(
                                                                    ctx,
                                                                    if (isFa) "حساب فعال شد" else "Account is active",
                                                                    Toast.LENGTH_SHORT,
                                                                ).show()
                                                            }
                                                            .onFailure { err ->
                                                                val msg = FirefoxCoreManager.friendlyFirefoxError(err.message ?: "error", isFa)
                                                                statusMsg = msg
                                                                ScanManager.logExternal("Firefox activate failed: $msg", LogLevel.ERR)
                                                                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                                                            }
                                                    } finally {
                                                        accountBusyId = null
                                                    }
                                                }
                                            },
                                            onRefresh = {
                                                if (accountBusyId != null) return@FirefoxAccountCard
                                                scope.launch {
                                                    accountBusyId = acc.id
                                                    statusMsg = ""
                                                    try {
                                                        FirefoxCoreManager.refreshAccount(acc.id)
                                                            .onSuccess {
                                                                val checked = FirefoxCoreManager.state.value.accounts
                                                                    .firstOrNull { it.id == acc.id }
                                                                val msg = when {
                                                                    checked == null ->
                                                                        if (isFa) "حساب در فهرست هسته پیدا نشد" else "Account not found in core list"
                                                                    checked.active ->
                                                                        if (isFa) "حساب فعال است" else "Account is active"
                                                                    checked.status.isNotBlank() && checked.status != "ready" ->
                                                                        if (isFa) "حساب فعال نیست: ${checked.status}" else "Account not active: ${checked.status}"
                                                                    else ->
                                                                        if (isFa) "حساب آماده است ولی فعال نیست" else "Account is ready but not active"
                                                                }
                                                                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                                            }
                                                            .onFailure { err ->
                                                                val msg = FirefoxCoreManager.friendlyFirefoxError(err.message ?: "error", isFa)
                                                                statusMsg = msg
                                                                ScanManager.logExternal("Firefox refresh failed: $msg", LogLevel.ERR)
                                                                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                                                            }
                                                    } finally {
                                                        accountBusyId = null
                                                    }
                                                }
                                            },
                                            onRemove = {
                                                if (accountBusyId == null) {
                                                    accountToRemove = acc
                                                }
                                            },
                                        )
                                    }
                                }
                            } else {
                                item {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(16.dp),
                                        color = c.surface,
                                        border = BorderStroke(1.dp, c.hairline),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Surface(
                                                modifier = Modifier.size(38.dp),
                                                shape = RoundedCornerShape(11.dp),
                                                color = c.statusGreen.copy(alpha = if (c.isDark) 0.14f else 0.10f),
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Text("∞", color = c.statusGreen, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                            Text(
                                                text = s.firefox.noAccountHint,
                                                fontFamily = VazirmatnFontFamily,
                                                color = c.inkSecondary,
                                                fontSize = 12.5.sp,
                                                lineHeight = 19.sp,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                            }

                            val pending = signInState
                            if (pending != null && pending.needsInput) {
                                item {
                                    MachinedCard(
                                        modifier = Modifier.fillMaxWidth(),
                                        cornerRadius = 16.dp,
                                        borderColor = c.accent.copy(alpha = 0.55f),
                                        borderWidth = 1.2.dp,
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(15.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Text(
                                                text = pending.message.ifBlank { s.firefox.verifyPrompt },
                                                fontFamily = VazirmatnFontFamily,
                                                color = c.accent,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                lineHeight = 19.sp,
                                            )
                                            if (pending.error.isNotEmpty()) {
                                                Text(
                                                    text = pending.error,
                                                    fontFamily = VazirmatnFontFamily,
                                                    color = c.statusRed,
                                                    fontSize = 11.5.sp,
                                                )
                                            }
                                            FxInputBox(
                                                value = verifyCode,
                                                hint = "123456",
                                                keyboardType = KeyboardType.Number,
                                                onValueChange = { verifyCode = it },
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                PrimaryPillButton(
                                                    text = s.firefox.submitCode,
                                                    containerColor = c.accent,
                                                    contentColor = c.accentInk,
                                                    onClick = {
                                                        scope.launch {
                                                            FirefoxCoreManager.answerSignIn(pending.id, verifyCode.trim())
                                                                .onSuccess { signInState = it }
                                                                .onFailure { statusMsg = FirefoxCoreManager.friendlyFirefoxError(it.message ?: "error", isFa) }
                                                        }
                                                    },
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Surface(
                                                    modifier = Modifier
                                                        .height(54.dp)
                                                        .clip(RoundedCornerShape(27.dp))
                                                        .clickable {
                                                            scope.launch {
                                                                FirefoxCoreManager.cancelSignIn(pending.id)
                                                                signInState = null
                                                            }
                                                        },
                                                    shape = RoundedCornerShape(27.dp),
                                                    color = c.surfaceElevated,
                                                    border = BorderStroke(1.dp, c.hairline),
                                                ) {
                                                    Box(
                                                        contentAlignment = Alignment.Center,
                                                        modifier = Modifier.padding(horizontal = 18.dp),
                                                    ) {
                                                        Text(
                                                            s.firefox.cancel,
                                                            fontFamily = VazirmatnFontFamily,
                                                            color = c.inkPrimary,
                                                            fontSize = 13.sp,
                                                            fontWeight = FontWeight.Medium,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            item {
                                MachinedCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    cornerRadius = 18.dp,
                                ) {
                                    Column(
                                        modifier = Modifier.padding(15.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        SlidingGlassSegmentedControl(
                                            options = listOf(
                                                FirefoxLoginMode.BROWSER to s.firefox.loginBrowser,
                                                FirefoxLoginMode.DIRECT to s.firefox.loginDirect,
                                            ),
                                            selected = loginMode,
                                            onSelect = {
                                                loginMode = it
                                                statusMsg = ""
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                            height = 40.dp,
                                            fontSize = 12.sp,
                                            accentActiveBorder = c.accent.copy(alpha = 0.50f),
                                        )

                                        AnimatedContent(
                                            targetState = loginMode,
                                            transitionSpec = {
                                                (fadeIn(tween(if (reducedMotion) 0 else 200, easing = FastOutSlowInEasing)) togetherWith
                                                    fadeOut(tween(if (reducedMotion) 0 else 150))) using
                                                    SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 0.9f, stiffness = 340f) }
                                            },
                                            label = "firefoxLoginMode",
                                        ) { currentMode ->
                                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                                if (currentMode == FirefoxLoginMode.BROWSER) {
                                                    Text(
                                                        text = s.firefox.browserHint,
                                                        fontFamily = VazirmatnFontFamily,
                                                        color = c.inkSecondary,
                                                        fontSize = 12.sp,
                                                        lineHeight = 18.sp,
                                                    )
                                                    FxInputBox(
                                                        value = email,
                                                        hint = s.firefox.emailOptionalHint,
                                                        keyboardType = KeyboardType.Email,
                                                        onValueChange = { email = it },
                                                    )
                                                    PrimaryPillButton(
                                                        text = s.firefox.loginBtn,
                                                        containerColor = c.accent,
                                                        contentColor = c.accentInk,
                                                        onClick = {
                                                            statusMsg = ""
                                                            browserError = ""
                                                            browserStatus = ""
                                                            if (fxState.coreReady) {
                                                                showBrowserDialog = true
                                                            } else {
                                                                scope.launch {
                                                                    if (FirefoxCoreManager.ensureRunning(ctx)) {
                                                                        showBrowserDialog = true
                                                                    }
                                                                }
                                                            }
                                                        },
                                                        modifier = Modifier.fillMaxWidth(),
                                                    )
                                                } else {
                                                    FxInputBox(
                                                        value = email,
                                                        hint = s.firefox.emailLabel,
                                                        keyboardType = KeyboardType.Email,
                                                        onValueChange = { email = it },
                                                    )
                                                    FxInputBox(
                                                        value = password,
                                                        hint = s.firefox.passwordLabel,
                                                        isPassword = true,
                                                        keyboardType = KeyboardType.Password,
                                                        onValueChange = { password = it },
                                                    )
                                                    PrimaryPillButton(
                                                        text = s.firefox.signInAction,
                                                        containerColor = c.accent,
                                                        contentColor = c.accentInk,
                                                        onClick = {
                                                            if (email.isBlank() || password.isBlank()) return@PrimaryPillButton
                                                            statusMsg = ""
                                                            scope.launch {
                                                                FirefoxCoreManager.startDirectSignIn(email.trim(), password)
                                                                    .onSuccess { signInState = it }
                                                                    .onFailure { statusMsg = FirefoxCoreManager.friendlyFirefoxError(it.message ?: "error", isFa) }
                                                            }
                                                        },
                                                        modifier = Modifier.fillMaxWidth(),
                                                    )
                                                }
                                            }
                                        }

                                        AnimatedVisibility(
                                            visible = statusMsg.isNotEmpty(),
                                            enter = expandVertically(tween(if (reducedMotion) 0 else 240, easing = FastOutSlowInEasing)) + fadeIn(tween(if (reducedMotion) 0 else 200)),
                                            exit = shrinkVertically(tween(if (reducedMotion) 0 else 200, easing = FastOutSlowInEasing)) + fadeOut(tween(if (reducedMotion) 0 else 150)),
                                        ) {
                                            Surface(
                                                modifier = Modifier.fillMaxWidth(),
                                                shape = RoundedCornerShape(10.dp),
                                                color = c.statusRed.copy(alpha = if (c.isDark) 0.14f else 0.08f),
                                                border = BorderStroke(1.dp, c.statusRed.copy(alpha = 0.35f)),
                                            ) {
                                                Text(
                                                    text = statusMsg,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                                    color = c.statusRed,
                                                    fontSize = 11.5.sp,
                                                    fontFamily = VazirmatnFontFamily,
                                                    lineHeight = 17.sp,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            item {
                                Text(
                                    text = s.firefox.notice,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 10.5.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val recSelected = fxState.selection.isEmpty()
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = fxState.coreReady) {
                                        scope.launch {
                                            FirefoxCoreManager.setLocation("")
                                            closeAfterSelectionFeedback()
                                        }
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = if (recSelected) c.accent else c.surface,
                                border = BorderStroke(1.dp, if (recSelected) c.accent else c.hairline),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = s.firefox.recommended,
                                        fontFamily = VazirmatnFontFamily,
                                        color = if (recSelected) c.accentInk else c.inkPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            val fastSelected = fxState.selection == "fastest"
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = fxState.coreReady) {
                                        scope.launch {
                                            FirefoxCoreManager.setLocation("fastest")
                                            closeAfterSelectionFeedback()
                                        }
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = if (fastSelected) c.accent else c.surface,
                                border = BorderStroke(1.dp, if (fastSelected) c.accent else c.hairline),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = s.firefox.fastest,
                                        fontFamily = VazirmatnFontFamily,
                                        color = if (fastSelected) c.accentInk else c.inkPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            Surface(
                                modifier = Modifier
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = !fxState.isPinging) {
                                        scope.launch {
                                            pingErrorMsg = ""
                                            val ready = if (fxState.coreReady) true else FirefoxCoreManager.ensureRunning(ctx)
                                            if (!ready) {
                                                val msg = FirefoxCoreManager.state.value.coreError.ifBlank {
                                                    if (isFa) "هسته فایرفاکس آماده نیست" else "Firefox core is not ready"
                                                }
                                                pingErrorMsg = msg
                                                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                                                return@launch
                                            }
                                            FirefoxCoreManager.pingLocations()
                                                .onSuccess { summary ->
                                                    val msg = if (summary.answered > 0) {
                                                        if (isFa) {
                                                            "${summary.answered} از ${summary.total} سرور پاسخ داد · سریع‌ترین: ${summary.fastestName} (${summary.fastestMs} ms)"
                                                        } else {
                                                            "${summary.answered}/${summary.total} answered · Fastest: ${summary.fastestName} (${summary.fastestMs} ms)"
                                                        }
                                                    } else {
                                                        val err = if (isFa) "هیچ سروری پاسخ نداد" else "No location answered"
                                                        pingErrorMsg = err
                                                        err
                                                    }
                                                    ScanManager.logExternal("Firefox ping: ${summary.answered}/${summary.total}", LogLevel.OK)
                                                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                                                }
                                                .onFailure { err ->
                                                    val msg = FirefoxCoreManager.friendlyFirefoxError(err.message ?: "error", isFa)
                                                    pingErrorMsg = msg
                                                    ScanManager.logExternal("Firefox ping failed: $msg", LogLevel.ERR)
                                                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                                                }
                                        }
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = c.surface,
                                border = BorderStroke(1.dp, c.hairline),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                ) {
                                    RefreshIcon(
                                        color = if (fxState.isPinging) c.inkMuted else c.accent,
                                        size = 14.dp,
                                    )
                                    Text(
                                        text = if (fxState.isPinging) s.firefox.pingAllBusy else s.firefox.pingAll,
                                        fontFamily = VazirmatnFontFamily,
                                        color = if (fxState.isPinging) c.inkMuted else c.inkPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = fxState.isPinging,
                            enter = expandVertically(tween(if (reducedMotion) 0 else 240, easing = FastOutSlowInEasing)) + fadeIn(tween(if (reducedMotion) 0 else 200)),
                            exit = shrinkVertically(tween(if (reducedMotion) 0 else 200, easing = FastOutSlowInEasing)) + fadeOut(tween(if (reducedMotion) 0 else 150)),
                        ) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator(
                                    color = c.accent,
                                    trackColor = c.surfaceElevated,
                                    strokeWidth = 3.4.dp,
                                    wavelength = 24.dp,
                                    amplitude = 2.4.dp,
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = pingErrorMsg.isNotEmpty(),
                            enter = expandVertically(tween(if (reducedMotion) 0 else 240, easing = FastOutSlowInEasing)) + fadeIn(tween(if (reducedMotion) 0 else 200)),
                            exit = shrinkVertically(tween(if (reducedMotion) 0 else 200, easing = FastOutSlowInEasing)) + fadeOut(tween(if (reducedMotion) 0 else 150)),
                        ) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = c.statusRed.copy(alpha = if (c.isDark) 0.14f else 0.08f),
                                border = BorderStroke(1.dp, c.statusRed.copy(alpha = 0.35f)),
                            ) {
                                Text(
                                    text = pingErrorMsg,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.statusRed,
                                    fontSize = 11.5.sp,
                                    lineHeight = 17.sp,
                                )
                            }
                        }

                        if (fxState.locations.isEmpty()) {
                            Surface(
                                modifier = Modifier.fillMaxWidth().height(180.dp),
                                shape = RoundedCornerShape(16.dp),
                                color = c.surface,
                                border = BorderStroke(1.dp, c.hairline),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = s.firefox.noServersYet,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkMuted,
                                        fontSize = 13.sp,
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 240.dp, max = 390.dp),
                                contentPadding = PaddingValues(bottom = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(fxState.locations, key = { it.code }) { loc ->
                                    Box(modifier = Modifier.animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140))) {
                                        FirefoxLocationRow(
                                            loc = loc,
                                            selected = fxState.selection.equals(loc.code, ignoreCase = true),
                                            onClick = {
                                                scope.launch {
                                                    FirefoxCoreManager.setLocation(loc.code)
                                                    closeAfterSelectionFeedback()
                                                }
                                            },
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

    if (showBrowserDialog) {
        FirefoxBrowserSignInDialog(
            initialEmail = email,
            statusText = browserStatus,
            errorText = browserError,
            onDismiss = {
                val active = signInState
                if (active != null && !active.isFinished) {
                    scope.launch { FirefoxCoreManager.cancelSignIn(active.id) }
                    signInState = null
                }
                showBrowserDialog = false
                browserStatus = ""
                browserError = ""
            },
            onCapturedSession = { capturedEmail, sessionToken ->
                scope.launch {
                    val useEmail = FirefoxCoreManager.normalizeBrowserEmail(capturedEmail, email)
                    if (useEmail.isEmpty()) {
                        browserError = s.firefox.emailMissingError
                        statusMsg = s.firefox.emailMissingError
                        ScanManager.logExternal("Firefox login token captured but email missing", LogLevel.WARN)
                        return@launch
                    }
                    browserError = ""
                    browserStatus = s.firefox.sessionCaptured
                    ScanManager.logExternal("Firefox WebChannel session captured for $useEmail", LogLevel.OK)
                    FirefoxCoreManager.startBrowserSignIn(useEmail, sessionToken)
                        .onSuccess { started ->
                            signInState = started
                            browserStatus = s.firefox.waitingConfirm
                            ScanManager.logExternal("Firefox browser sign-in started (id=${started.id.take(6)})", LogLevel.INFO)
                        }
                        .onFailure { err ->
                            val msg = FirefoxCoreManager.friendlyFirefoxError(err.message ?: "error", isFa)
                            browserError = msg
                            statusMsg = msg
                            browserStatus = ""
                            ScanManager.logExternal("Firefox startBrowserSignIn failed: $msg", LogLevel.ERR)
                        }
                }
            },
        )
    }

    val pendingRemove = accountToRemove
    if (pendingRemove != null) {
        val display = pendingRemove.email.ifBlank { pendingRemove.name }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { if (accountBusyId == null) accountToRemove = null },
            containerColor = c.sheetSurface,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = {
                Text(
                    text = if (isFa) "حذف حساب فایرفاکس" else "Remove Firefox account",
                    fontFamily = VazirmatnFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                )
            },
            text = {
                Text(
                    text = if (isFa) {
                        "حساب «$display» و اطلاعات ورود ذخیره‌شده آن حذف می‌شود. ادامه می‌دهید؟"
                    } else {
                        "Remove \"$display\" and delete its stored credentials?"
                    },
                    fontFamily = VazirmatnFontFamily,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
            },
            confirmButton = {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = accountBusyId == null) {
                            scope.launch {
                                accountBusyId = pendingRemove.id
                                statusMsg = ""
                                try {
                                    FirefoxCoreManager.removeAccount(pendingRemove.id)
                                        .onSuccess {
                                            ScanManager.logExternal("Firefox account removed", LogLevel.OK)
                                            Toast.makeText(
                                                ctx,
                                                if (isFa) "حساب فایرفاکس حذف شد" else "Account removed",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                            accountToRemove = null
                                        }
                                        .onFailure { err ->
                                            val msg = FirefoxCoreManager.friendlyFirefoxError(err.message ?: "error", isFa)
                                            statusMsg = msg
                                            ScanManager.logExternal("Firefox remove failed: $msg", LogLevel.ERR)
                                            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                                        }
                                } finally {
                                    accountBusyId = null
                                }
                            }
                        },
                    shape = RoundedCornerShape(10.dp),
                    color = c.statusRed,
                ) {
                    Text(
                        text = when {
                            accountBusyId != null -> if (isFa) "در حال حذف…" else "Removing…"
                            isFa -> "حذف"
                            else -> "Remove"
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                        fontFamily = VazirmatnFontFamily,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = accountBusyId == null) { accountToRemove = null },
                    shape = RoundedCornerShape(10.dp),
                    color = c.surfaceElevated,
                ) {
                    Text(
                        text = s.firefox.cancel,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            },
        )
    }
}

@Composable
private fun FirefoxAccountCard(
    account: FirefoxAccount,
    isBusy: Boolean,
    isThisBusy: Boolean,
    onActivate: () -> Unit,
    onRefresh: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val display = account.email.ifBlank { account.name }
    val initial = display.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "F"
    val remGb = "%.1f GB".format(account.remainingBytes / (1024f * 1024f * 1024f))
    val pct = if (account.unlimited) 0f else (account.usedPercent / 100.0).toFloat().coerceIn(0f, 1f)

    MachinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isBusy, onClick = onActivate),
        cornerRadius = 16.dp,
        backgroundColor = if (account.active) c.surfaceElevated else c.surface,
        borderColor = if (account.active) c.statusGreen.copy(alpha = 0.55f) else c.hairline,
        borderWidth = if (account.active) 1.2.dp else 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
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
                    Surface(
                        modifier = Modifier.size(38.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = if (account.active) c.statusGreen.copy(alpha = if (c.isDark) 0.18f else 0.12f) else c.chipMuted,
                        border = BorderStroke(
                            1.dp,
                            if (account.active) c.statusGreen.copy(alpha = 0.45f) else c.hairline,
                        ),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = initial,
                                color = if (account.active) c.statusGreen else c.inkPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = display,
                                color = c.inkPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (account.active) {
                                Text(
                                    text = s.activeLabel,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.statusGreen,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            } else {
                                Text(
                                    text = s.firefox.tapToUse,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 10.5.sp,
                                )
                            }
                            if (account.unlimited || account.limitBytes <= 0L) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = c.statusGreen.copy(alpha = if (c.isDark) 0.14f else 0.10f),
                                ) {
                                    Text(
                                        text = s.firefox.unlimitedLabel,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.statusGreen,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !isBusy, onClick = onRefresh),
                        shape = RoundedCornerShape(10.dp),
                        color = c.surface,
                        border = BorderStroke(1.dp, c.hairline),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            RefreshIcon(color = if (isBusy) c.inkMuted else c.accent, size = 16.dp)
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !isBusy, onClick = onRemove),
                        shape = RoundedCornerShape(10.dp),
                        color = c.statusRed.copy(alpha = if (c.isDark) 0.14f else 0.09f),
                        border = BorderStroke(1.dp, c.statusRed.copy(alpha = 0.34f)),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            TrashIcon(color = if (isBusy) c.inkMuted else c.statusRed, size = 16.dp)
                        }
                    }
                }
            }

            if (isThisBusy) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator(
                        color = c.accent,
                        trackColor = c.surfaceElevated,
                        strokeWidth = 3.2.dp,
                        wavelength = 22.dp,
                        amplitude = 2.2.dp,
                    )
                }
            }

            if ((account.status.isNotBlank() && account.status != "ready") || account.reason.isNotBlank()) {
                Text(
                    text = listOf(account.status, account.reason)
                        .filter { it.isNotBlank() }
                        .joinToString(" · "),
                    fontFamily = VazirmatnFontFamily,
                    color = c.statusRed,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
            }

            if (!account.unlimited && account.limitBytes > 0L) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        app.subscanner.android.ui.components.WavyLinearProgressIndicator(
                            progress = pct,
                            color = if (pct > 0.85f) c.statusRed else c.statusGreen,
                            trackColor = c.surfaceElevated,
                            strokeWidth = 4.dp,
                            wavelength = 24.dp,
                            amplitude = 2.4.dp,
                            animated = false,
                        )
                    }
                    Text(
                        text = s.firefox.quotaLeft(remGb),
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkMuted,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun FirefoxLocationRow(
    loc: FirefoxLocation,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalSubColors.current
    val pingColor = when {
        loc.pingMs in 1..179 -> c.statusGreen
        loc.pingMs in 180..349 -> c.signalAmber
        loc.pingMs >= 350 -> c.statusRed
        else -> c.inkMuted
    }

    val rowBg by animateColorAsState(
        targetValue = if (selected) c.surfaceElevated else Color.Transparent,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "firefoxLocationBg",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f),
        ) {
            app.subscanner.android.ui.components.CountryCodeBadge(
                code = loc.code,
                size = 38.dp,
                highlighted = selected,
                backgroundColor = c.surfaceElevated,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = loc.name.ifBlank { loc.code },
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (loc.city.isNotEmpty()) {
                    Text(
                        text = loc.city,
                        color = c.inkMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (loc.pingMs > 0L) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = "${loc.pingMs} ms",
                        color = pingColor,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else if (loc.pingError.isNotEmpty()) {
                val isFaRow = LocalLayoutDirection.current == LayoutDirection.Rtl
                Text(
                    text = if (isFaRow) "بی‌پاسخ" else "No answer",
                    fontFamily = VazirmatnFontFamily,
                    color = c.statusRed,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(c.primaryPill),
                    contentAlignment = Alignment.Center,
                ) {
                    CheckIcon(color = c.primaryPillInk, size = 12.dp)
                }
            }
        }
    }
}

@Composable
private fun FxInputBox(
    value: String,
    hint: String,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    onValueChange: (String) -> Unit,
) {
    val c = LocalSubColors.current
    val outerDir = LocalLayoutDirection.current
    var showPassword by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = c.consoleBg,
        border = BorderStroke(1.dp, c.hairline),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    CompositionLocalProvider(LocalLayoutDirection provides outerDir) {
                        Text(
                            text = hint,
                            color = c.inkMuted,
                            fontSize = 12.5.sp,
                            fontFamily = VazirmatnFontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        singleLine = true,
                        visualTransformation = if (isPassword && !showPassword) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                        textStyle = TextStyle(
                            color = c.inkPrimary,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                        ),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (isPassword) {
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { showPassword = !showPassword }
                        .padding(4.dp),
                ) {
                    if (showPassword) {
                        EyeOffIcon(color = c.inkMuted, size = 16.dp)
                    } else {
                        EyeIcon(color = c.accent, size = 16.dp)
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun FirefoxBrowserSignInDialog(
    initialEmail: String,
    statusText: String,
    errorText: String,
    onDismiss: () -> Unit,
    onCapturedSession: (email: String, sessionToken: String) -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val hookJs = remember { FirefoxCoreManager.buildWebChannelHookJs() }
    var loadProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    // Destroy WebView & wipe Mozilla auth cookies/cache when closing the sign-in dialog
    DisposableEffect(Unit) {
        onDispose {
            val wv = webViewRef
            webViewRef = null
            runCatching {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies(null)
                cm.flush()
            }
            if (wv != null) {
                runCatching {
                    wv.removeJavascriptInterface("ArmanFxa")
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.clearHistory()
                    wv.clearCache(true)
                    wv.destroy()
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(modifier = Modifier.fillMaxSize().background(c.sheetSurface)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = c.surface,
                border = BorderStroke(0.5.dp, c.hairline),
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Surface(
                                modifier = Modifier.size(30.dp),
                                shape = RoundedCornerShape(9.dp),
                                color = c.surfaceElevated,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "Fx",
                                        color = c.inkPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                            Text(
                                text = s.firefox.loginBtn,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Surface(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onDismiss),
                            shape = CircleShape,
                            color = c.surfaceElevated,
                            border = BorderStroke(1.dp, c.hairline),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                CloseIcon(color = c.inkPrimary, size = 14.dp)
                            }
                        }
                    }
                    if (loadProgress in 1..99) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            app.subscanner.android.ui.components.WavyLinearProgressIndicator(
                                progress = loadProgress / 100f,
                                color = c.accent,
                                trackColor = c.surfaceElevated,
                                strokeWidth = 3.dp,
                                wavelength = 24.dp,
                                amplitude = 2.2.dp,
                                animated = true,
                            )
                        }
                    }
                }
            }

            if (errorText.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = c.statusRed.copy(alpha = if (c.isDark) 0.18f else 0.12f),
                ) {
                    Text(
                        text = errorText,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        fontFamily = VazirmatnFontFamily,
                        color = c.statusRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 18.sp,
                    )
                }
            } else if (statusText.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = c.statusGreen.copy(alpha = if (c.isDark) 0.16f else 0.10f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(c.statusGreen),
                        )
                        Text(
                            text = statusText,
                            fontFamily = VazirmatnFontFamily,
                            color = c.statusGreen,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 18.sp,
                        )
                    }
                }
            }

            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        webViewRef = this
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)

                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            javaScriptCanOpenWindowsAutomatically = false
                            setSupportMultipleWindows(false)
                            allowFileAccess = false
                            allowContentAccess = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            userAgentString = FirefoxCoreManager.FIREFOX_USER_AGENT
                        }

                        var lastToken = ""
                        val webViewInstance = this
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun postMessage(raw: String) {
                                    // Verify WebView origin on the main thread before handling any JS bridge call
                                    webViewInstance.post {
                                        if (!isTrustedFxaOrigin(webViewInstance.url)) {
                                            ScanManager.logExternal("Blocked ArmanFxa message from untrusted origin", LogLevel.WARN)
                                            return@post
                                        }
                                        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@post
                                        if (obj.optString("kind") != "webchannel") return@post
                                        val detail = obj.optJSONObject("detail") ?: return@post
                                        val id = detail.optString("id")
                                        val msg = detail.optJSONObject("message") ?: return@post
                                        val cmd = msg.optString("command")
                                        val msgId = if (msg.has("messageId")) msg.get("messageId") else JSONObject.NULL
                                        if (cmd.startsWith("fxaccounts:")) {
                                            ScanManager.logExternal("FxA WebChannel ← $cmd", LogLevel.INFO)
                                        }
                                        when (cmd) {
                                            "fxaccounts:fxa_status" -> {
                                                val data = JSONObject()
                                                    .put("capabilities", JSONObject())
                                                    .put("signedInUser", JSONObject.NULL)
                                                val js = FirefoxCoreManager.buildWebChannelReplyJs(
                                                    id = id,
                                                    messageId = msgId,
                                                    command = cmd,
                                                    dataJson = data.toString(),
                                                )
                                                webViewInstance.evaluateJavascript(js, null)
                                            }
                                            "fxaccounts:can_link_account" -> {
                                                val js = FirefoxCoreManager.buildWebChannelReplyJs(
                                                    id = id,
                                                    messageId = msgId,
                                                    command = cmd,
                                                    dataJson = "{\"ok\":true}",
                                                )
                                                webViewInstance.evaluateJavascript(js, null)
                                            }
                                            "fxaccounts:login", "fxaccounts:oauth_login" -> {
                                                val data = msg.optJSONObject("data") ?: return@post
                                                val rawTok = data.optString("sessionToken").ifBlank { data.optString("token") }
                                                val tok = FirefoxCoreManager.normalizeSessionToken(rawTok)
                                                if (!FirefoxCoreManager.isValidSessionToken(tok)) {
                                                    ScanManager.logExternal("FxA $cmd ignored: invalid session token format", LogLevel.WARN)
                                                    return@post
                                                }
                                                if (tok == lastToken) return@post
                                                lastToken = tok
                                                val em = data.optString("email")
                                                onCapturedSession(em, tok)
                                            }
                                        }
                                    }
                                }
                            },
                            "ArmanFxa",
                        )

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val target = request?.url?.toString()
                                if (!isAllowedAuthNavigationUrl(target)) {
                                    ScanManager.logExternal("Blocked navigation outside Mozilla sign-in domains", LogLevel.WARN)
                                    return true
                                }
                                return false
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                if (isTrustedFxaOrigin(url)) view?.evaluateJavascript(hookJs, null)
                            }

                            override fun onPageCommitVisible(view: WebView?, url: String?) {
                                if (isTrustedFxaOrigin(url)) view?.evaluateJavascript(hookJs, null)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (isTrustedFxaOrigin(url)) view?.evaluateJavascript(hookJs, null)
                            }
                        }

                        loadUrl(FirefoxCoreManager.loginUrl(initialEmail))
                    }
                },
            )
        }
    }
}