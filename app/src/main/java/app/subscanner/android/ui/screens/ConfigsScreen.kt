package app.subscanner.android.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.subscanner.android.core.CountryGroup
import app.subscanner.android.core.PinnedNode
import app.subscanner.android.core.ScanUiState
import app.subscanner.android.core.SubParser
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.XrayConfigBuilder
import app.subscanner.android.ui.components.AviationChip
import app.subscanner.android.ui.components.BookmarkIcon
import app.subscanner.android.ui.components.CopyIcon
import app.subscanner.android.ui.components.FileTxtIcon
import app.subscanner.android.ui.components.PlusIcon
import app.subscanner.android.ui.components.QrIcon
import app.subscanner.android.ui.components.MachinedCard
import app.subscanner.android.ui.components.MinimalEmptyState
import app.subscanner.android.ui.components.PowerIcon
import app.subscanner.android.ui.components.ShareIcon
import app.subscanner.android.ui.components.SignalBars
import app.subscanner.android.ui.components.TrashIcon
import app.subscanner.android.ui.components.countryFlagEmoji
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily
import kotlinx.coroutines.launch

/**
 * «کانفیگ‌ها» / Configs tab (Armin, 2026-12-27): ONE unified list and NO
 * sources section at all. Subs (personal + imported .txt) are plain rows
 * at the top; tapping a sub opens its configs in a sheet. Sub configs
 * also merge into the normal country lists below, each carrying a tag
 * with its sub's name. Scan is global: one «اسکن همه» scans everything
 * (every sub incl. the default, txt files, pasted subs). Adding happens from the
 * Add button's sheet. Then pinned, fastest, and country groups.
 */
@Composable
fun ConfigsScreen(
    state: ScanUiState,
    activeNodeKey: String?,
    pinnedIds: Set<String>,
    onSelectCountry: (CountryGroup) -> Unit,
    onRefreshPrivateSub: (String) -> Unit,
    onRefreshAllPrivateSubs: () -> Unit,
    onRemovePrivateSub: (String) -> Unit,
    onProbePrivateSub: (String) -> Unit,
    onConnectNode: (VerifiedNode) -> Unit,
    onTogglePinNode: (VerifiedNode) -> Unit,
    onCopyRaw: (String) -> Unit,
    onConnectPinned: (PinnedNode) -> Unit,
    onRePingPinned: (String) -> Unit,
    onScanAllPinned: () -> Unit,
    onRemovePinned: (String) -> Unit,
    onPasteSingleConfig: () -> Unit,
    onRenamePrivateSub: (String, String) -> Unit,
    onRenameImportedFile: (String, String) -> Unit,
    onImportTxt: () -> Unit,
    onScanQr: () -> Unit,
    onRemoveImportedFile: (String) -> Unit,
    onProbeImportedFile: (String) -> Unit,
    onScanNow: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val isFa = state.settings.language == app.subscanner.android.core.AppLanguage.FA
    var query by remember { mutableStateOf("") }
    // Personal subs expand/collapse inline, configs directly below the card.
    var addSheetOpen by remember { mutableStateOf(false) }
    var selectedSubId by remember { mutableStateOf<String?>(null) }

    // Scan results + verified sub/txt configs, merged by country.
    val mergedCountries = remember(state) { state.mergedCountries() }
    val filtered = remember(mergedCountries, query) {
        if (query.isBlank()) mergedCountries
        else mergedCountries.filter { app.subscanner.android.core.CountryMatcher.matches(query, it.code, it.country) }
    }
    val filteredPinned = remember(state.pinnedNodes, query) {
        if (query.isBlank()) state.pinnedNodes
        else state.pinnedNodes.filter {
            app.subscanner.android.core.CountryMatcher.matches(query, it.countryCode, "${it.country} ${it.remark}")
        }
    }
    val filteredSubs = remember(state.privateSubs, query) {
        if (query.isBlank()) state.privateSubs
        else state.privateSubs.filter {
            it.name.contains(query, ignoreCase = true) || it.url.contains(query, ignoreCase = true)
        }
    }
    val filteredFiles = remember(state.importedFiles, query) {
        if (query.isBlank()) state.importedFiles
        else state.importedFiles.filter { it.displayName.contains(query, ignoreCase = true) }
    }
    val isBatchScanningPinned = state.pinnedNodes.isNotEmpty() && state.pinnedNodes.any { it.id in state.probingPinnedIds }
    val fastest = remember(mergedCountries) {
        mergedCountries.sortedBy { it.bestPingMs }.take(6)
    }
    val maxPing = remember(fastest) { (fastest.maxOfOrNull { it.bestPingMs } ?: 400).coerceAtLeast(150) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Color.Transparent),
        contentPadding = PaddingValues(top = 16.dp, bottom = 124.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = s.navConfigs,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.privateSubs.isNotEmpty()) {
                        Surface(
                            modifier = Modifier
                                .height(34.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .clickable(onClick = onRefreshAllPrivateSubs),
                            shape = RoundedCornerShape(99.dp),
                            color = c.accentContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                app.subscanner.android.ui.components.RefreshIcon(color = c.accentOnContainer, size = 14.dp)
                            }
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .height(34.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .clickable(enabled = !state.isRunning, onClick = onScanNow),
                        shape = RoundedCornerShape(99.dp),
                        color = if (state.isRunning) c.surface else c.primaryPill,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            PowerIcon(
                                color = if (state.isRunning) c.inkMuted else c.primaryPillInk,
                                size = 12.dp,
                            )
                            Text(
                                text = s.scanNow,
                                fontFamily = VazirmatnFontFamily,
                                color = if (state.isRunning) c.inkMuted else c.primaryPillInk,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .height(34.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .clickable { addSheetOpen = true },
                        shape = RoundedCornerShape(99.dp),
                        color = c.accent,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            PlusIcon(color = c.accentInk, size = 13.dp)
                            Text(
                                text = s.addSourceBtn,
                                fontFamily = VazirmatnFontFamily,
                                color = c.accentInk,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    }
                }
                Spacer(Modifier.height(10.dp))
                MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 13.dp) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        app.subscanner.android.ui.components.SearchIcon(color = c.inkMuted, size = 16.dp)
                        Box(modifier = Modifier.weight(1f)) {
                            if (query.isEmpty()) {
                                Text(
                                    text = s.searchCountry,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 13.sp,
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 13.sp,
                                ),
                                cursorBrush = SolidColor(c.accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        // Subs as plain tappable rows (NO sources section, NO scan links):
        // tap opens the sub's configs; rename lives in that sheet.
        items(filteredSubs, key = { "psub:${it.id}" }) { sub ->
            val results = state.privateSubNodeResults[sub.id].orEmpty()
            val reachable = results.values.count { it.pingMs > 0 }
            val bestPing = results.values.filter { it.pingMs > 0 }.minOfOrNull { it.pingMs }
            val days = sub.daysLeft()
            val meta = buildString {
                append("${sub.configCount} ${s.nodesUnit}")
                if (reachable > 0) append(" · $reachable ✓ · ${bestPing}ms")
                when {
                    sub.isExpired() -> append(if (isFa) " · منقضی‌شده" else " · Expired")
                    days != null -> append(if (isFa) " · $days روز مانده" else " · $days d left")
                }
                if (sub.id in state.probingSubIds || sub.id in state.refreshingSubIds) {
                    append(" · ${s.testingPing}")
                }
            }
            Box(modifier = Modifier.animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140)).padding(horizontal = 18.dp)) {
                MachinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedSubId = sub.id },
                    cornerRadius = 16.dp,
                    borderColor = if (sub.lastError.isNotEmpty() && sub.configCount == 0) {
                        c.statusRed.copy(alpha = 0.45f)
                    } else {
                        c.accent.copy(alpha = 0.28f)
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AviationChip(text = "VIP", highlighted = !sub.isExpired())
                        Spacer(Modifier.width(9.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = sub.name.ifBlank { sub.url },
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = meta,
                                fontFamily = VazirmatnFontFamily,
                                color = if (reachable > 0) c.statusGreen else c.inkMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = if (isFa) "‹" else "›",
                            color = c.inkMuted,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
        items(filteredFiles, key = { "txt:${it.id}" }) { file ->
            val results = state.privateSubNodeResults[file.id].orEmpty()
            val reachable = results.values.count { it.pingMs > 0 }
            val bestPing = results.values.filter { it.pingMs > 0 }.minOfOrNull { it.pingMs }
            val meta = buildString {
                append(s.txtConfigsCount(file.configCount))
                if (reachable > 0) append(" · $reachable ✓ · ${bestPing}ms")
                if (file.id in state.probingSubIds) append(" · ${s.testingPing}")
            }
            Box(modifier = Modifier.animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140)).padding(horizontal = 18.dp)) {
                MachinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedSubId = file.id },
                    cornerRadius = 16.dp,
                    borderColor = c.accent.copy(alpha = 0.28f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AviationChip(text = if (file.origin == "paste") "SUB" else "TXT", highlighted = true)
                        Spacer(Modifier.width(9.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = file.displayName,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = meta,
                                fontFamily = VazirmatnFontFamily,
                                color = if (reachable > 0) c.statusGreen else c.inkMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = if (isFa) "‹" else "›",
                            color = c.inkMuted,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // Saved & Pinned configs + Scan All + 1-tap Paste (supports raw configs AND private subscription URLs!)
        if (query.isBlank() || filteredPinned.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = s.pinnedSection,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkSecondary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.pinnedNodes.isNotEmpty()) {
                            Surface(
                                modifier = Modifier
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .clickable(enabled = !isBatchScanningPinned, onClick = onScanAllPinned),
                                shape = RoundedCornerShape(99.dp),
                                color = if (isBatchScanningPinned) c.surface else c.primaryPill,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    app.subscanner.android.ui.components.RefreshIcon(
                                        color = if (isBatchScanningPinned) c.inkMuted else c.primaryPillInk,
                                        size = 12.dp,
                                    )
                                    Text(
                                        text = if (isBatchScanningPinned) s.testingPing else s.scanPinnedBtn,
                                        fontFamily = VazirmatnFontFamily,
                                        color = if (isBatchScanningPinned) c.inkMuted else c.primaryPillInk,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item {
                AnimatedVisibility(
                    visible = isBatchScanningPinned,
                    enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
                    exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(150)),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                        androidx.compose.runtime.CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
                        ) {
                            app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator(
                                color = c.accent,
                                trackColor = c.surfaceElevated,
                                strokeWidth = 3.8.dp,
                                wavelength = 26.dp,
                                amplitude = 2.8.dp,
                            )
                        }
                    }
                }
            }
            if (filteredPinned.isEmpty() && filteredSubs.isEmpty() && query.isBlank()) {
                item {
                    Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                        MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
                            Text(
                                text = if (isFa) {
                                    "کانفیگ تکی/چندتایی یا لینک ساب شخصی را کپی کنید و از دکمه‌ی «افزودن» بالا بچسبانید."
                                } else {
                                    "Copy single/multiple configs or a private subscription URL, then paste via Add above."
                                },
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 11.5.sp,
                                lineHeight = 18.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            } else if (filteredPinned.isNotEmpty()) {
                items(filteredPinned, key = { "pin-${it.id}" }) { pinned ->
                    val isActive = pinned.id == activeNodeKey
                    val isProbing = pinned.id in state.probingPinnedIds
                    val pingText = when {
                        isProbing -> s.probingPing
                        pinned.lastPingMs > 0 -> "${pinned.lastPingMs}ms"
                        pinned.lastPingMs < 0 -> s.pingUnreachable
                        else -> "—"
                    }
                    val pingColor = when {
                        isProbing -> c.signalAmber
                        pinned.lastPingMs in 1..159 -> c.statusGreen
                        pinned.lastPingMs in 160..299 -> c.signalAmber
                        pinned.lastPingMs >= 300 || pinned.lastPingMs < 0 -> c.statusRed
                        else -> c.inkMuted
                    }
                    Box(modifier = Modifier.animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140)).padding(horizontal = 18.dp)) {
                        MachinedCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 15.dp,
                            borderColor = if (isActive) c.statusGreen.copy(alpha = 0.55f) else c.hairline,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                app.subscanner.android.ui.components.CountryCodeBadge(
                                    code = pinned.countryCode,
                                    size = 36.dp,
                                    highlighted = isActive,
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = pinned.remark.ifBlank { pinned.exitIp },
                                        fontFamily = VazirmatnFontFamily,
                                        color = if (isActive) c.statusGreen else c.inkPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Text(
                                            text = "${pinned.countryCode} · ${pinned.protocol.uppercase()} ·",
                                            color = c.inkMuted,
                                            fontSize = 10.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                        )
                                        Text(
                                            text = pingText,
                                            color = pingColor,
                                            fontSize = 10.5.sp,
                                            fontFamily = if (isProbing || pinned.lastPingMs < 0) VazirmatnFontFamily else FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(6.dp))
                                Surface(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable(enabled = !isProbing) { onRePingPinned(pinned.id) },
                                    shape = RoundedCornerShape(9.dp),
                                    color = c.surfaceElevated,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, c.hairline),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        app.subscanner.android.ui.components.RefreshIcon(
                                            color = if (isProbing) c.inkMuted else c.accent,
                                            size = 14.dp,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(6.dp))
                                Surface(
                                    modifier = Modifier
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable { onConnectPinned(pinned) },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (isActive) c.statusGreen else c.primaryPill,
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                                        Text(
                                            text = if (isActive) s.activeLabel else s.connectShort,
                                            fontFamily = VazirmatnFontFamily,
                                            color = if (isActive) androidx.compose.ui.graphics.Color.White else c.primaryPillInk,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(5.dp))
                                Surface(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable { onRemovePinned(pinned.id) },
                                    shape = RoundedCornerShape(9.dp),
                                    color = c.statusRed.copy(alpha = if (c.isDark) 0.12f else 0.08f),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        TrashIcon(color = c.statusRed, size = 14.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // FocusFlight peeking region card carousel with flag & relative speed bar
        if (fastest.isNotEmpty() && query.isBlank()) {
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(fastest, key = { "top-${it.code}" }) { group ->
                        val isBest = group.code == fastest.first().code
                        val speedFrac = (1f - (group.bestPingMs.toFloat() / (maxPing * 1.2f))).coerceIn(0.25f, 1f)
                        Surface(
                            modifier = Modifier
                                .animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140))
                                .width(148.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onSelectCountry(group) },
                            shape = RoundedCornerShape(16.dp),
                            color = c.surface,
                            border = androidx.compose.foundation.BorderStroke(
                                if (isBest) 1.2.dp else 1.dp,
                                if (isBest) c.statusGreen.copy(alpha = 0.60f) else c.hairline,
                            ),
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(countryFlagEmoji(group.code), fontSize = 20.sp)
                                    AviationChip(text = group.code, highlighted = isBest)
                                }
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = group.country,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${group.bestPingMs}ms · ${group.count}",
                                    style = TextStyle(
                                        color = if (isBest) c.statusGreen else c.inkMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                                Spacer(Modifier.height(8.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(c.hairline),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(speedFrac)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(if (isBest) c.statusGreen else c.accent),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty() && state.pinnedNodes.isEmpty() && state.privateSubs.isEmpty() && state.importedFiles.isEmpty()) {
            item {
                MinimalEmptyState(
                    title = s.emptyCountriesTitle,
                    subtitle = s.emptyCountriesSubtitle,
                )
            }
        } else {
            items(filtered, key = { it.code }) { group ->
                Box(modifier = Modifier.animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140)).padding(horizontal = 18.dp)) {
                    CountryRowCard(
                        group = group,
                        isTop = group.code == fastest.firstOrNull()?.code,
                        onClick = { onSelectCountry(group) },
                    )
                }
            }
        }

    }

    if (addSheetOpen) {
        AddSheet(
            onDismiss = { addSheetOpen = false },
            onPaste = {
                addSheetOpen = false
                onPasteSingleConfig()
            },
            onImportTxt = {
                addSheetOpen = false
                onImportTxt()
            },
            onScanQr = {
                addSheetOpen = false
                onScanQr()
            },
        )
    }

    val selectedSub = state.privateSubs.firstOrNull { it.id == selectedSubId }
    val selectedFile = state.importedFiles.firstOrNull { it.id == selectedSubId }
    if (selectedSub != null || selectedFile != null) {
        SubDetailSheet(
            title = selectedSub?.name?.ifBlank { selectedSub.url } ?: selectedFile!!.displayName,
            badge = when {
                selectedSub != null -> "VIP"
                selectedFile!!.origin == "paste" -> "SUB"
                else -> "TXT"
            },
            configs = selectedSub?.cachedConfigs ?: selectedFile!!.cachedConfigs,
            results = state.privateSubNodeResults[selectedSubId].orEmpty(),
            isProbing = selectedSubId in state.probingSubIds,
            isRefreshing = selectedSubId in state.refreshingSubIds,
            subMeta = selectedSub?.let { sub ->
                val usedGb = "%.2f".format(sub.usedBytes / (1024f * 1024f * 1024f))
                val remGb = "%.2f".format(sub.remainingBytes / (1024f * 1024f * 1024f))
                val totalGb = "%.2f".format(sub.totalBytes / (1024f * 1024f * 1024f))
                buildString {
                    if (sub.isUnlimited) {
                        append(if (isFa) "حجم نامحدود · مصرف‌شده: $usedGb GB" else "Unlimited · Used: $usedGb GB")
                    } else {
                        append(if (isFa) "مصرف: $usedGb از $totalGb GB · مانده: $remGb GB" else "Used: $usedGb / $totalGb GB · Left: $remGb GB")
                    }
                    if (sub.lastError.isNotEmpty()) append("\n${sub.lastError}")
                }
            } ?: selectedFile?.addedAt?.takeIf { it.isNotBlank() },
            pinnedIds = pinnedIds,
            activeNodeKey = activeNodeKey,
            onDismiss = { selectedSubId = null },
            onProbeAll = {
                if (selectedSub != null) onProbePrivateSub(selectedSub.id)
                else if (selectedFile != null) onProbeImportedFile(selectedFile.id)
            },
            onRefresh = selectedSub?.let { sub -> { onRefreshPrivateSub(sub.id) } },
            onCopySubLink = selectedSub?.let { sub -> { onCopyRaw(sub.url) } },
            onDelete = {
                if (selectedSub != null) onRemovePrivateSub(selectedSub.id)
                else if (selectedFile != null) onRemoveImportedFile(selectedFile.id)
                selectedSubId = null
            },
            onRename = { newName ->
                if (selectedSub != null) onRenamePrivateSub(selectedSub.id, newName)
                else if (selectedFile != null) onRenameImportedFile(selectedFile.id, newName)
            },
            onConnectNode = onConnectNode,
            onTogglePin = onTogglePinNode,
            onCopyRaw = onCopyRaw,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CountryDetailSheet(
    group: CountryGroup,
    sourceTags: Map<String, String> = emptyMap(),
    pinnedIds: Set<String>,
    activeNodeKey: String?,
    onDismiss: () -> Unit,
    onConnectNode: (VerifiedNode) -> Unit,
    onTogglePin: (VerifiedNode) -> Unit,
    onCopyNode: (VerifiedNode) -> Unit,
    onCopyAll: () -> Unit,
    onShare: () -> Unit,
    onSaveFile: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    var closing by remember { mutableStateOf(false) }
    // Programmatic dismissal must run the Material3 hide animation first;
    // flipping the parent state directly removed the sheet in one frame.
    fun closeAnimated(after: () -> Unit = {}) {
        if (closing) return
        closing = true
        if (reducedMotion) {
            after()
            onDismiss()
        } else {
            scope.launch {
                try { sheetState.hide() } finally { after(); onDismiss() }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.sheetSurface,
        contentColor = c.inkPrimary,
        scrimColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = if (c.isDark) 0.68f else 0.44f),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    app.subscanner.android.ui.components.CountryCodeBadge(
                        code = group.code,
                        size = 44.dp,
                        highlighted = true,
                    )
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text(
                                group.country,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            AviationChip(text = group.code, highlighted = true)
                        }
                        Text(
                            "${group.count} ${s.nodesUnit} · best ${group.bestPingMs}ms",
                            style = TextStyle(
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 12.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.statusRed.copy(alpha = 0.12f))
                        .clickable { closeAnimated { onDelete() } }
                        .padding(9.dp),
                ) {
                    TrashIcon(color = c.statusRed, size = 17.dp)
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetActionButton(s.copyAll, onCopyAll, Modifier.weight(1f)) {
                    CopyIcon(color = c.inkPrimary, size = 15.dp)
                }
                SheetActionButton(s.shareTxt, onShare, Modifier.weight(1f)) {
                    ShareIcon(color = c.inkPrimary, size = 15.dp)
                }
                SheetActionButton(s.saveTxt, onSaveFile, Modifier.weight(1f))
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height((group.items.size * 78).coerceIn(130, 360).dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(group.items, key = { "${it.exitIp}:${it.rawConfig.hashCode()}" }) { node ->
                    val nodeKey = node.details.dedupKey()
                    val isPinned = nodeKey in pinnedIds
                    val isActive = nodeKey == activeNodeKey
                    val remark = remember(node.rawConfig) {
                        SubParser.extractRemark(node.rawConfig).ifBlank { node.exitIp }
                    }
                    MachinedCard(
                        modifier = Modifier
                            .animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140))
                            .fillMaxWidth()
                            .clickable { onCopyNode(node) },
                        cornerRadius = 12.dp,
                        backgroundColor = c.surfaceElevated,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = remark,
                                    fontFamily = VazirmatnFontFamily,
                                    color = if (isActive) c.statusGreen else c.inkPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sourceTag = sourceTags[nodeKey]
                                if (sourceTag != null) {
                                    Spacer(Modifier.height(4.dp))
                                    Surface(
                                        shape = RoundedCornerShape(99.dp),
                                        color = c.accentContainer,
                                    ) {
                                        Text(
                                            text = sourceTag,
                                            fontFamily = VazirmatnFontFamily,
                                            color = c.accentOnContainer,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = "${node.details.protocol.uppercase()} · ${node.details.net.uppercase()} · ${node.pingMs}ms",
                                    style = TextStyle(color = c.inkMuted, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isActive) c.statusGreen else c.surfaceElevated)
                                    .clickable { onConnectNode(node) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                PowerIcon(
                                    color = if (isActive) androidx.compose.ui.graphics.Color.White else c.statusGreen,
                                    size = 15.dp,
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onTogglePin(node) }
                                    .padding(6.dp),
                            ) {
                                BookmarkIcon(
                                    color = if (isPinned) c.signalAmber else c.inkMuted,
                                    filled = isPinned,
                                    size = 16.dp,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onCopyNode(node) }
                                    .padding(6.dp),
                            ) {
                                CopyIcon(color = c.inkMuted, size = 15.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    val c = LocalSubColors.current
    Surface(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(11.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(11.dp),
        color = c.surfaceElevated,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 8.dp),
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}


/**
 * Add sheet (Armin, 2026-12-27): EVERYTHING is added sub-style — paste
 * configs (local sub) or a sub URL (subscription), or import a .txt
 * file (local sub). No scan links, no raw link editor.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddSheet(
    onDismiss: () -> Unit,
    onPaste: () -> Unit,
    onImportTxt: () -> Unit,
    onScanQr: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    var closing by remember { mutableStateOf(false) }
    // Programmatic dismissal must run the Material3 hide animation first;
    // flipping the parent state directly removed the sheet in one frame.
    fun closeAnimated(after: () -> Unit = {}) {
        if (closing) return
        closing = true
        if (reducedMotion) {
            after()
            onDismiss()
        } else {
            scope.launch {
                try { sheetState.hide() } finally { after(); onDismiss() }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.sheetSurface,
        contentColor = c.inkPrimary,
        scrimColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = if (c.isDark) 0.68f else 0.44f),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = s.addSheetTitle,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )

            // 1) Paste configs / personal sub link from clipboard
            MachinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { closeAnimated { onPaste() } },
                cornerRadius = 16.dp,
                borderColor = c.accent.copy(alpha = 0.35f),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(c.accentContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        CopyIcon(color = c.accentOnContainer, size = 17.dp)
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = s.addPasteTitle,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = s.addPasteDesc,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkMuted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }

            // 2) Import .txt file -> local sub card
            MachinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { closeAnimated { onImportTxt() } },
                cornerRadius = 16.dp,
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(c.surfaceElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        FileTxtIcon(color = c.accent, size = 17.dp)
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = s.importTxt,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = s.addTxtDesc,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkMuted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }

            // 3) Scan QR code -> same auto-detected import pipeline
            MachinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { closeAnimated { onScanQr() } },
                cornerRadius = 16.dp,
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(c.surfaceElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        QrIcon(color = c.accent, size = 18.dp)
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = s.scanQrTitle,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = s.scanQrDesc,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkMuted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }

        }
    }
}

/**
 * A sub rename can be saved (and its sheet dismissed) only for a real
 * change: blank or unchanged names keep the sheet open (Armin,
 * 2026-12-28: after tapping Save the sheet must go down by itself).
 */
internal fun subRenameSaveDismisses(draft: String, currentTitle: String): Boolean {
    val trimmed = draft.trim()
    return trimmed.isNotEmpty() && trimmed != currentTitle
}

/**
 * A sub's own configs (Armin, 2026-12-27): tapping a sub row in
 * «کانفیگ‌ها» opens this sheet listing ALL its configs — verified ones
 * first by ping, the rest after — with connect/pin/copy per config and
 * ping-all / refresh / copy-link / delete for the sub itself. The same
 * configs also live tagged in the country lists.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SubDetailSheet(
    title: String,
    badge: String,
    configs: List<String>,
    results: Map<String, VerifiedNode>,
    isProbing: Boolean,
    isRefreshing: Boolean,
    subMeta: String?,
    pinnedIds: Set<String>,
    activeNodeKey: String?,
    onDismiss: () -> Unit,
    onProbeAll: () -> Unit,
    onRefresh: (() -> Unit)?,
    onCopySubLink: (() -> Unit)?,
    onDelete: () -> Unit,
    onRename: (String) -> Unit,
    onConnectNode: (VerifiedNode) -> Unit,
    onTogglePin: (VerifiedNode) -> Unit,
    onCopyRaw: (String) -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    var closing by remember { mutableStateOf(false) }
    // Programmatic dismissal must run the Material3 hide animation first;
    // flipping the parent state directly removed the sheet in one frame.
    fun closeAnimated(after: () -> Unit = {}) {
        if (closing) return
        closing = true
        if (reducedMotion) {
            after()
            onDismiss()
        } else {
            scope.launch {
                try { sheetState.hide() } finally { after(); onDismiss() }
            }
        }
    }
    val rows = remember(configs, results) {
        configs.mapNotNull { raw ->
            val details = SubParser.parseConfig(raw) ?: return@mapNotNull null
            Triple(raw, details, results[details.dedupKey()])
        }.sortedWith(
            compareBy<Triple<String, app.subscanner.android.core.NodeDetails, VerifiedNode?>> {
                if (it.third != null && it.third!!.pingMs > 0) 0 else 1
            }.thenBy { it.third?.pingMs ?: Int.MAX_VALUE },
        )
    }
    val reachable = rows.count { it.third != null && it.third!!.pingMs > 0 }
    var nameDraft by remember(title) { mutableStateOf(title) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // Saving a new sub name closes the sheet (Armin, 2026-12-28); an
    // invalid/unchanged name never reaches here because Save stays
    // disabled, so the sheet simply stays open in that case.
    fun saveNameAndDismiss() {
        if (!subRenameSaveDismisses(nameDraft, title)) return
        keyboardController?.hide()
        focusManager.clearFocus()
        closeAnimated { onRename(nameDraft.trim()) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.sheetSurface,
        contentColor = c.inkPrimary,
        scrimColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = if (c.isDark) 0.68f else 0.44f),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AviationChip(text = badge, highlighted = true)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${rows.size} ${s.nodesUnit} · $reachable ✓",
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkMuted,
                        fontSize = 12.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.statusRed.copy(alpha = 0.12f))
                        .clickable { closeAnimated { onDelete() } }
                        .padding(9.dp),
                ) {
                    TrashIcon(color = c.statusRed, size = 17.dp)
                }
            }
            // Editable sub name (Armin, 2026-12-27): custom name persists
            // on the row and as the tag on this sub's configs.
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = s.renameSubLabel,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.consoleBg)
                            .padding(horizontal = 13.dp, vertical = 12.dp),
                    ) {
                        if (nameDraft.isEmpty()) {
                            Text(
                                text = s.subNameHint,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 13.sp,
                            )
                        }
                        BasicTextField(
                            value = nameDraft,
                            onValueChange = { nameDraft = it },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { saveNameAndDismiss() }),
                            textStyle = TextStyle(
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 13.sp,
                            ),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .height(42.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .clickable(enabled = subRenameSaveDismisses(nameDraft, title)) {
                                saveNameAndDismiss()
                            },
                        shape = RoundedCornerShape(11.dp),
                        color = if (subRenameSaveDismisses(nameDraft, title)) c.accent else c.surfaceElevated,
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 14.dp)) {
                            Text(
                                text = s.saveNameBtn,
                                fontFamily = VazirmatnFontFamily,
                                color = if (subRenameSaveDismisses(nameDraft, title)) c.accentInk else c.inkMuted,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
            if (!subMeta.isNullOrBlank()) {
                Text(
                    text = subMeta,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetActionButton(
                    if (isProbing) s.testingPing else s.pingAllBtn,
                    onProbeAll,
                    Modifier.weight(1f),
                ) {
                    app.subscanner.android.ui.components.RefreshIcon(color = c.inkPrimary, size = 15.dp)
                }
                if (onRefresh != null) {
                    SheetActionButton(s.refreshSubBtn, onRefresh, Modifier.weight(1f)) {
                        app.subscanner.android.ui.components.RefreshIcon(
                            color = if (isRefreshing) c.accent else c.inkPrimary,
                            size = 15.dp,
                        )
                    }
                }
                if (onCopySubLink != null) {
                    SheetActionButton(s.copySubLinkBtn, onCopySubLink, Modifier.weight(1f)) {
                        CopyIcon(color = c.inkPrimary, size = 15.dp)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            if (rows.isEmpty()) {
                Text(
                    text = s.subNoConfigs,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkMuted,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height((rows.size * 72).coerceIn(130, 380).dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(rows, key = { it.first.hashCode().toString() + it.second.dedupKey() }) { (raw, details, verified) ->
                        val nodeKey = details.dedupKey()
                        val isPinned = nodeKey in pinnedIds
                        val isActive = nodeKey == activeNodeKey
                        val node = verified ?: VerifiedNode(
                            rawConfig = raw,
                            details = details,
                            pingMs = 0,
                            exitIp = "",
                            country = "",
                            countryCode = "",
                        )
                        val remark = remember(raw) {
                            SubParser.extractRemark(raw).ifBlank { details.host }
                        }
                        MachinedCard(
                            modifier = Modifier
                                .animateItem(fadeInSpec = tween(180), placementSpec = spring(dampingRatio = 0.9f, stiffness = 350f), fadeOutSpec = tween(140))
                                .fillMaxWidth()
                                .clickable { onCopyRaw(raw) },
                            cornerRadius = 12.dp,
                            backgroundColor = c.surfaceElevated,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = remark,
                                        fontFamily = VazirmatnFontFamily,
                                        color = if (isActive) c.statusGreen else c.inkPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = buildString {
                                            append("${details.protocol.uppercase()} · ${details.net.uppercase()}")
                                            if (verified != null && verified.pingMs > 0) {
                                                append(" · ${verified.countryCode} · ${verified.pingMs}ms")
                                            }
                                        },
                                        style = TextStyle(color = c.inkMuted, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isActive) c.statusGreen else c.surfaceElevated)
                                        .clickable { onConnectNode(node) }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                ) {
                                    PowerIcon(
                                        color = if (isActive) androidx.compose.ui.graphics.Color.White else c.statusGreen,
                                        size = 15.dp,
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onTogglePin(node) }
                                        .padding(6.dp),
                                ) {
                                    BookmarkIcon(
                                        color = if (isPinned) c.signalAmber else c.inkMuted,
                                        filled = isPinned,
                                        size = 16.dp,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onCopyRaw(raw) }
                                        .padding(6.dp),
                                ) {
                                    CopyIcon(color = c.inkMuted, size = 15.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
