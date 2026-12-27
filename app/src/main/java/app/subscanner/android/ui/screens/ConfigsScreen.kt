package app.subscanner.android.ui.screens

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
import app.subscanner.android.ui.ExportHelper
import app.subscanner.android.ui.components.CopyIcon
import app.subscanner.android.ui.components.FileTxtIcon
import app.subscanner.android.ui.components.LinkIcon
import app.subscanner.android.ui.components.PlusIcon
import app.subscanner.android.ui.components.MachinedCard
import app.subscanner.android.ui.components.MinimalEmptyState
import app.subscanner.android.ui.components.PowerIcon
import app.subscanner.android.ui.components.ShareIcon
import app.subscanner.android.ui.components.SignalBars
import app.subscanner.android.ui.components.TrashIcon
import app.subscanner.android.ui.components.countryFlagEmoji
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.VazirmatnFontFamily

/**
 * «کانفیگ‌ها» / Configs tab (Armin, 2026-12-27): ONE unified list. Every
 * source — pasted personal sub, imported .txt file, scan link — is a card
 * in «منابع من» at the top. Sub/txt configs are NOT expandable under the
 * card: they merge into the normal country lists below, each carrying a
 * tag with its sub's name (Armin, 2026-12-27).
 * Adding happens from the Add button's sheet; there is no old Sources
 * section anymore. Then pinned, fastest, and country groups.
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
    onUpdateLinks: (String) -> Unit,
    onImportTxt: () -> Unit,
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
    val linkLines = remember(state.linksText) {
        state.linksText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    }
    val filteredFiles = remember(state.importedFiles, query) {
        if (query.isBlank()) state.importedFiles
        else state.importedFiles.filter { it.fileName.contains(query, ignoreCase = true) }
    }
    val filteredLinks = remember(linkLines, query) {
        if (query.isBlank()) linkLines
        else linkLines.filter { it.contains(query, ignoreCase = true) }
    }
    val hasSources = filteredSubs.isNotEmpty() || filteredFiles.isNotEmpty() || filteredLinks.isNotEmpty()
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

        // «منابع من»: every source as a card — personal subs, txt files, links.
        if (hasSources || query.isBlank()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = s.mySourcesTitle,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkSecondary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.privateSubs.isNotEmpty()) {
                            Surface(
                                modifier = Modifier
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .clickable(onClick = onRefreshAllPrivateSubs),
                                shape = RoundedCornerShape(99.dp),
                                color = c.accentContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    app.subscanner.android.ui.components.RefreshIcon(color = c.accentOnContainer, size = 12.dp)
                                    Text(
                                        text = s.refreshAll,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.accentOnContainer,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .height(28.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .clickable(enabled = !state.isRunning, onClick = onScanNow),
                            shape = RoundedCornerShape(99.dp),
                            color = if (state.isRunning) c.surface else c.primaryPill,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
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
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
            if (!hasSources) {
                item {
                    Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                        MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
                            Text(
                                text = s.emptySourcesHint,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 11.5.sp,
                                lineHeight = 18.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }
            items(filteredSubs, key = { "psub:${it.id}" }) { sub ->
                val isRefreshing = sub.id in state.refreshingSubIds
                val days = sub.daysLeft()
                val expired = sub.isExpired()
                val usedGb = "%.2f".format(sub.usedBytes / (1024f * 1024f * 1024f))
                val remGb = "%.2f".format(sub.remainingBytes / (1024f * 1024f * 1024f))
                val totalGb = "%.2f".format(sub.totalBytes / (1024f * 1024f * 1024f))
                val expireText = when {
                    days == null -> if (isFa) "بدون انقضا" else "No expiry"
                    expired -> if (isFa) "منقضی‌شده" else "Expired"
                    days == 0 -> if (isFa) "امروز منقضی می‌شود" else "Expires today"
                    else -> if (isFa) "$days روز مانده" else "$days d left"
                }
                val expireColor = when {
                    expired -> c.statusRed
                    days != null && days <= 3 -> c.signalAmber
                    else -> c.statusGreen
                }
                Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                    MachinedCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 16.dp,
                        borderColor = if (sub.lastError.isNotEmpty() && sub.configCount == 0) {
                            c.statusRed.copy(alpha = 0.45f)
                        } else {
                            c.accent.copy(alpha = 0.28f)
                        },
                    ) {
                        Column(modifier = Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AviationChip(text = "VIP", highlighted = !expired)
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
                                        text = "${sub.configCount} ${s.nodesUnit} · $expireText",
                                        fontFamily = VazirmatnFontFamily,
                                        color = expireColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = !isRefreshing) { onRefreshPrivateSub(sub.id) }
                                        .padding(7.dp),
                                ) {
                                    app.subscanner.android.ui.components.RefreshIcon(
                                        color = if (isRefreshing) c.accent else c.inkSecondary,
                                        size = 16.dp,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onRemovePrivateSub(sub.id) }
                                        .padding(7.dp),
                                ) {
                                    TrashIcon(color = c.inkMuted, size = 16.dp)
                                }
                            }

                            if (isRefreshing) {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
                                ) {
                                    app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator(
                                        color = c.accent,
                                        trackColor = c.surfaceElevated,
                                        strokeWidth = 3.4.dp,
                                        wavelength = 24.dp,
                                        amplitude = 2.4.dp,
                                    )
                                }
                            } else if (!sub.isUnlimited) {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
                                ) {
                                    app.subscanner.android.ui.components.WavyLinearProgressIndicator(
                                        progress = sub.usageFraction,
                                        color = when {
                                            sub.usageFraction >= 0.9f -> c.statusRed
                                            sub.usageFraction >= 0.72f -> c.signalAmber
                                            else -> c.accent
                                        },
                                        trackColor = c.surfaceElevated,
                                        strokeWidth = 3.8.dp,
                                        wavelength = 24.dp,
                                        amplitude = 2.3.dp,
                                        animated = false,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = if (isFa) "مصرف: $usedGb از $totalGb GB" else "Used: $usedGb / $totalGb GB",
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkSecondary,
                                        fontSize = 11.sp,
                                    )
                                    Text(
                                        text = if (isFa) "مانده: $remGb GB" else "Left: $remGb GB",
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            } else {
                                Text(
                                    text = if (isFa) "حجم نامحدود · مصرف‌شده: $usedGb GB" else "Unlimited · Used: $usedGb GB",
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.statusGreen,
                                    fontSize = 11.sp,
                                )
                            }

                            if (sub.lastError.isNotEmpty()) {
                                Text(
                                    text = sub.lastError,
                                    fontFamily = FontFamily.Monospace,
                                    color = c.statusRed,
                                    fontSize = 10.5.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            SourceStatusRow(
                                results = state.privateSubNodeResults[sub.id].orEmpty(),
                                totalConfigs = sub.configCount,
                                isProbing = sub.id in state.probingSubIds,
                                isFa = isFa,
                                onProbeAll = { onProbePrivateSub(sub.id) },
                            )
                        }
                    }
                }
            }
            items(filteredFiles, key = { "txt:${it.id}" }) { file ->
                Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                    MachinedCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 16.dp,
                        borderColor = c.accent.copy(alpha = 0.28f),
                    ) {
                        Column(modifier = Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AviationChip(text = "TXT", highlighted = true)
                                Spacer(Modifier.width(9.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.fileName,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = s.txtConfigsCount(file.configCount) +
                                            if (file.addedAt.isNotBlank()) " · ${file.addedAt}" else "",
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkMuted,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onRemoveImportedFile(file.id) }
                                        .padding(7.dp),
                                ) {
                                    TrashIcon(color = c.inkMuted, size = 16.dp)
                                }
                            }
                            SourceStatusRow(
                                results = state.privateSubNodeResults[file.id].orEmpty(),
                                totalConfigs = file.configCount,
                                isProbing = file.id in state.probingSubIds,
                                isFa = isFa,
                                onProbeAll = { onProbeImportedFile(file.id) },
                            )
                        }
                    }
                }
            }
            itemsIndexed(filteredLinks, key = { _, url -> "link:$url" }) { _, url ->
                val isRepo = Regex("^https?://github\\.com/[^/]+/[^/]+/?$").matches(url)
                val badge = when {
                    isRepo -> "REPO"
                    url.contains("sub", ignoreCase = true) -> "SUB"
                    else -> "RAW"
                }
                Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                    MachinedCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 16.dp,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AviationChip(text = badge, highlighted = isRepo)
                            Spacer(Modifier.width(9.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = url.removePrefix("https://").removePrefix("http://"),
                                    color = c.inkPrimary,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = s.linkSourceHint,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 10.5.sp,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onCopyRaw(url) }
                                    .padding(7.dp),
                            ) {
                                CopyIcon(color = c.inkMuted, size = 16.dp)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        onUpdateLinks(linkLines.filterNot { it == url }.joinToString("\n"))
                                    }
                                    .padding(7.dp),
                            ) {
                                TrashIcon(color = c.inkMuted, size = 16.dp)
                            }
                        }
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
            if (isBatchScanningPinned) {
                item {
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
                    Box(modifier = Modifier.padding(horizontal = 18.dp)) {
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
                Box(modifier = Modifier.padding(horizontal = 18.dp)) {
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
        AddSourceSheet(
            linksText = state.linksText,
            onDismiss = { addSheetOpen = false },
            onPaste = {
                addSheetOpen = false
                onPasteSingleConfig()
            },
            onAddLink = { url ->
                val next = (linkLines + url.lines().map { it.trim() }.filter { it.isNotEmpty() })
                    .distinct()
                    .joinToString("\n")
                onUpdateLinks(next)
                addSheetOpen = false
            },
            onImportTxt = {
                addSheetOpen = false
                onImportTxt()
            },
            onUpdateLinks = onUpdateLinks,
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
                        .clickable {
                            onDelete()
                            onDismiss()
                        }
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
 * Add-source sheet (Armin, 2026-12-27): the ONLY place sources are added —
 * paste configs/sub link, add a scan link, or import a .txt file (which
 * becomes a local sub card). Raw link editing lives here too, collapsed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddSourceSheet(
    linksText: String,
    onDismiss: () -> Unit,
    onPaste: () -> Unit,
    onAddLink: (String) -> Unit,
    onImportTxt: () -> Unit,
    onUpdateLinks: (String) -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draftUrl by remember { mutableStateOf("") }
    var rawEditorOpen by remember { mutableStateOf(false) }
    val lineCount = linksText.lineSequence().map { it.trim() }.count { it.isNotEmpty() }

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
                    .clickable(onClick = onPaste),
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
                    .clickable(onClick = onImportTxt),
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

            // 3) Scan source link
            MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(c.surfaceElevated),
                            contentAlignment = Alignment.Center,
                        ) {
                            LinkIcon(color = c.accent, size = 17.dp)
                        }
                        Spacer(Modifier.width(11.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = s.addLinkTitle,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = s.addLinkDesc,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.consoleBg)
                            .padding(horizontal = 13.dp, vertical = 13.dp),
                    ) {
                        if (draftUrl.isEmpty()) {
                            Text(
                                text = s.addSourcePlaceholder,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 13.sp,
                            )
                        }
                        BasicTextField(
                            value = draftUrl,
                            onValueChange = { draftUrl = it },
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            modifier = Modifier
                                .height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    val pasted = ExportHelper.readClipboardText(context).trim()
                                    if (pasted.isNotEmpty()) draftUrl = pasted
                                },
                            shape = RoundedCornerShape(10.dp),
                            color = c.surfaceElevated,
                            border = androidx.compose.foundation.BorderStroke(1.dp, c.hairline),
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 16.dp)) {
                                Text(
                                    s.pasteClipboard,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    val cleaned = draftUrl.trim()
                                    if (cleaned.isNotEmpty()) onAddLink(cleaned)
                                },
                            shape = RoundedCornerShape(10.dp),
                            color = c.accent,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    s.add,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.accentInk,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }

                    // Raw link editor, collapsed inside the sheet
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { rawEditorOpen = !rawEditorOpen }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = s.rawLinksEditor + if (rawEditorOpen) " ▾" else " ▸",
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "$lineCount",
                            color = c.accent,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (rawEditorOpen) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(150.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.consoleBg)
                                .padding(12.dp),
                        ) {
                            BasicTextField(
                                value = linksText,
                                onValueChange = onUpdateLinks,
                                textStyle = TextStyle(
                                    color = c.inkPrimary,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 18.sp,
                                ),
                                cursorBrush = SolidColor(c.accent),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Status row on a personal-sub / txt source card: how many of its configs
 * are reachable (they appear tagged in the country lists below), the best
 * ping, and a ping-all action. No expandable config list (Armin 2026-12-27).
 */
@Composable
private fun SourceStatusRow(
    results: Map<String, VerifiedNode>,
    totalConfigs: Int,
    isProbing: Boolean,
    isFa: Boolean,
    onProbeAll: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val reachable = results.values.count { it.pingMs > 0 }
    val bestPing = results.values.filter { it.pingMs > 0 }.minOfOrNull { it.pingMs }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = when {
                isProbing -> s.testingPing
                reachable > 0 -> if (isFa) {
                    "$reachable از $totalConfigs سالم · بهترین ${bestPing}ms"
                } else {
                    "$reachable/$totalConfigs reachable · best ${bestPing}ms"
                }
                else -> if (isFa) {
                    "کانفیگ‌های سالم با تگ این منبع در لیست کشورها می‌آیند"
                } else {
                    "Reachable configs appear tagged in the country lists"
                }
            },
            fontFamily = VazirmatnFontFamily,
            color = if (reachable > 0) c.statusGreen else c.inkMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Surface(
            modifier = Modifier
                .height(28.dp)
                .clip(RoundedCornerShape(99.dp))
                .clickable(enabled = !isProbing && totalConfigs > 0, onClick = onProbeAll),
            shape = RoundedCornerShape(99.dp),
            color = c.accentContainer,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                app.subscanner.android.ui.components.RefreshIcon(color = c.accentOnContainer, size = 12.dp)
                Text(
                    text = if (isProbing) s.testingPing else s.pingAllBtn,
                    fontFamily = VazirmatnFontFamily,
                    color = c.accentOnContainer,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
