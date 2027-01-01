package app.subscanner.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TextButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedError
import app.subscanner.android.core.FeedMediaKind
import app.subscanner.android.core.FeedMessage
import app.subscanner.android.core.FeedBookmark
import app.subscanner.android.core.FeedPostSearch
import app.subscanner.android.core.FeedReplyTarget
import app.subscanner.android.core.FeedTimeline
import app.subscanner.android.core.FeedProfile
import app.subscanner.android.core.FeedTextParser
import app.subscanner.android.core.FeedTime
import app.subscanner.android.core.ParsedFeedText
import app.subscanner.android.core.RelativeTime
import app.subscanner.android.core.TelegramFeedRepository
import app.subscanner.android.core.TelegramFeedState
import app.subscanner.android.ui.components.AudioIcon
import app.subscanner.android.ui.components.ChevronEndIcon
import app.subscanner.android.ui.components.ChevronStartIcon
import app.subscanner.android.ui.components.CloseIcon
import app.subscanner.android.ui.components.FileTxtIcon
import app.subscanner.android.ui.components.LocationIcon
import app.subscanner.android.ui.components.MachinedCard
import app.subscanner.android.ui.components.MinimalEmptyState
import app.subscanner.android.ui.components.PersonIcon
import app.subscanner.android.ui.components.PhotoIcon
import app.subscanner.android.ui.components.PollIcon
import app.subscanner.android.ui.components.PrimaryPillButton
import app.subscanner.android.ui.components.RefreshIcon
import app.subscanner.android.ui.components.SearchIcon
import app.subscanner.android.ui.components.TelegramPlaneIcon
import app.subscanner.android.ui.components.TrashIcon
import app.subscanner.android.ui.components.VideoIcon
import app.subscanner.android.ui.components.WavyIndeterminateProgressIndicator
import app.subscanner.android.ui.theme.LocalReducedMotion
import app.subscanner.android.ui.theme.LocalStrings
import app.subscanner.android.ui.theme.LocalSubColors
import app.subscanner.android.ui.theme.Strings
import app.subscanner.android.ui.theme.VazirmatnFontFamily
import java.io.File
import java.text.SimpleDateFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Bidi-isolate an @username so it renders LTR-correct inside an RTL
 * paragraph while staying on the paragraph's start edge (same edge as
 * the channel title in both FA and EN).
 */
private fun bidiIsolate(text: String): String = "\u2066$text\u2069"

/**
 * Telegram tab: public channel posts over DNS (thefeed core).
 * Read-only by design — no login, no messenger, no X. Fully themed
 * through LocalSubColors, so theme mode + accent changes restyle it
 * exactly like Home/Configs/Settings.
 */
@Composable
fun TelegramScreen(language: AppLanguage) {
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current
    val state by TelegramFeedRepository.state.collectAsStateWithLifecycle()
    val isFa = language == AppLanguage.FA

    var openChannelName by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        TelegramFeedRepository.ensureLoaded(context)
    }
    DisposableEffect(Unit) {
        TelegramFeedRepository.setTelegramTabOpen(true)
        onDispose { TelegramFeedRepository.setTelegramTabOpen(false) }
    }

    val openChannel = state.channels.firstOrNull { it.name == openChannelName }
    BackHandler(enabled = openChannel != null) { openChannelName = null }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        AnimatedContent(
            targetState = openChannel?.name,
            transitionSpec = {
                val forward = targetState != null
                val dir = if (forward) 1 else -1
                (fadeIn(tween(if (reducedMotion) 0 else 220, easing = FastOutSlowInEasing)) +
                    slideInHorizontally(
                        tween(if (reducedMotion) 0 else 280, easing = FastOutSlowInEasing),
                    ) { dir * it / 8 }) togetherWith
                    (fadeOut(tween(if (reducedMotion) 0 else 160)) +
                        slideOutHorizontally(
                            tween(if (reducedMotion) 0 else 240, easing = FastOutSlowInEasing),
                        ) { -dir * it / 8 }) using
                    SizeTransform(clip = false) { _, _ ->
                        spring(dampingRatio = 0.92f, stiffness = 340f)
                    }
            },
            label = "telegramNav",
            modifier = Modifier.fillMaxSize(),
        ) { channelName ->
            val channel = state.channels.firstOrNull { it.name == channelName }
            if (channel == null) {
                TelegramChannelList(
                    state = state,
                    isFa = isFa,
                    onOpenChannel = { ch ->
                        openChannelName = ch.name
                        TelegramFeedRepository.openChannel(ch)
                    },
                )
            } else {
                TelegramChannelView(
                    state = state,
                    channel = channel,
                    isFa = isFa,
                    onBack = { openChannelName = null },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------
// Channel list
// ---------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramChannelList(
    state: TelegramFeedState,
    isFa: Boolean,
    onOpenChannel: (FeedChannel) -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var profileSheetOpen by rememberSaveable { mutableStateOf(false) }

    var menuChannelName by rememberSaveable { mutableStateOf<String?>(null) }
    var hiddenDialogOpen by rememberSaveable { mutableStateOf(false) }
    var feedView by rememberSaveable { mutableStateOf("channels") }
    val filtered = remember(state.channels, state.hiddenChannels, state.pinnedChannels, query) {
        val visible = state.visibleChannels
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            visible
        } else {
            visible.filter {
                it.title.lowercase().contains(q) || it.name.lowercase().contains(q)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = s.telegram.title,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = s.telegram.subtitle,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HeaderIconButton(
                        onClick = { profileSheetOpen = true },
                    ) {
                        TelegramPlaneIcon(color = c.inkPrimary, size = 17.dp)
                    }
                    HeaderIconButton(
                        onClick = { TelegramFeedRepository.refresh() },
                    ) {
                        RefreshIcon(
                            color = if (state.refreshing || state.loading) {
                                c.accent
                            } else {
                                c.inkPrimary
                            },
                            size = 16.dp,
                        )
                    }
                }
            }

            // Status line: profile, channel count, resolver health.
            TelegramStatusLine(state = state, isFa = isFa)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedViewChip(
                    label = s.telegram.viewChannels,
                    selected = feedView == "channels",
                    onClick = { feedView = "channels" },
                )
                FeedViewChip(
                    label = s.telegram.viewTimeline,
                    selected = feedView == "timeline",
                    onClick = { feedView = "timeline" },
                )
                FeedViewChip(
                    label = s.telegram.viewBookmarks,
                    selected = feedView == "bookmarks",
                    onClick = { feedView = "bookmarks" },
                )
            }

            // Search (channel list only)
            if (feedView == "channels") MachinedCard(
                modifier = Modifier.fillMaxWidth(), cornerRadius = 13.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    SearchIcon(color = c.inkMuted, size = 16.dp)
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                text = s.telegram.searchHint,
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
                    if (query.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .clickable { query = "" },
                            contentAlignment = Alignment.Center,
                        ) {
                            CloseIcon(color = c.inkMuted, size = 13.dp)
                        }
                    }
                }
            }
            if (feedView == "channels" && state.hiddenChannels.isNotEmpty()) {
                Text(
                    text = s.telegram.hiddenChannelsCount(state.hiddenChannels.size),
                    fontFamily = VazirmatnFontFamily,
                    color = c.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { hiddenDialogOpen = true }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
        }

        // Error banner (only when we also have cached content to show;
        // with no content the full empty/error state below covers it).
        AnimatedVisibility(
            visible = state.error != null && state.channels.isNotEmpty(),
            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(150)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.signalAmber.copy(alpha = if (c.isDark) 0.14f else 0.12f))
                    .border(
                        1.dp,
                        c.signalAmber.copy(alpha = 0.35f),
                        RoundedCornerShape(12.dp),
                    )
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(c.signalAmber),
                )
                Text(
                    text = s.telegram.cachedNote,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = s.telegram.retry,
                    fontFamily = VazirmatnFontFamily,
                    color = c.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { TelegramFeedRepository.refresh() }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
        }

        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = { TelegramFeedRepository.refresh() },
            modifier = Modifier.fillMaxSize(),
        ) {
            when {
                feedView == "timeline" -> {
                    TelegramTimeline(
                        state = state,
                        isFa = isFa,
                        onOpenChannel = onOpenChannel,
                    )
                }
                feedView == "bookmarks" -> {
                    TelegramBookmarks(
                        state = state,
                        isFa = isFa,
                        onOpenChannel = onOpenChannel,
                    )
                }
                state.loading && state.channels.isEmpty() -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 18.dp, end = 18.dp, top = 8.dp, bottom = 124.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                WavyIndeterminateProgressIndicator(
                                    color = c.accent,
                                    trackColor = c.surfaceElevated,
                                    strokeWidth = 3.2.dp,
                                    wavelength = 22.dp,
                                    amplitude = 2.2.dp,
                                )
                                Text(
                                    text = s.telegram.refreshing,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        items(6) { ChannelSkeletonRow() }
                    }
                }
                state.channels.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(Modifier.height(28.dp))
                        MinimalEmptyState(
                            title = if (state.error != null) {
                                s.telegram.errorRemote
                            } else {
                                s.telegram.emptyTitle
                            },
                            subtitle = state.error?.let { errorText(it, s) }
                                ?: s.telegram.emptySubtitle,
                        )
                        Spacer(Modifier.height(14.dp))
                        PrimaryPillButton(
                            text = s.telegram.retry,
                            onClick = { TelegramFeedRepository.refresh() },
                            modifier = Modifier.widthIn(min = 150.dp),
                        )
                    }
                }
                filtered.isEmpty() -> {
                    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                        Spacer(Modifier.height(28.dp))
                        val allHidden = query.isEmpty() &&
                            state.visibleChannels.isEmpty() &&
                            state.hiddenChannels.isNotEmpty()
                        MinimalEmptyState(
                            title = if (allHidden) {
                                s.telegram.allHiddenTitle
                            } else {
                                s.telegram.noResultsTitle
                            },
                            subtitle = if (allHidden) {
                                s.telegram.allHiddenSubtitle
                            } else {
                                s.telegram.noResultsSubtitle
                            },
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 18.dp, end = 18.dp, top = 8.dp, bottom = 124.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val pinnedPart = filtered.filter { it.name in state.pinnedChannels }
                        val restPart = filtered.filterNot { it.name in state.pinnedChannels }
                        if (pinnedPart.isNotEmpty()) {
                            item(key = "pinned-header") {
                                Text(
                                    text = s.telegram.pinnedSection,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                                )
                            }
                        }
                        items(pinnedPart + restPart, key = { it.name }) { channel ->
                            Box(
                                Modifier.animateItem(
                                    fadeInSpec = tween(180),
                                    placementSpec = spring(
                                        dampingRatio = 0.9f,
                                        stiffness = 350f,
                                    ),
                                    fadeOutSpec = tween(140),
                                ),
                            ) {
                                ChannelRow(
                                    state = state,
                                    channel = channel,
                                    isFa = isFa,
                                    pinned = channel.name in state.pinnedChannels,
                                    onClick = { onOpenChannel(channel) },
                                    onLongClick = { menuChannelName = channel.name },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val menuChannel = state.channels.firstOrNull { it.name == menuChannelName }
    if (menuChannel != null) {
        AlertDialog(
            onDismissRequest = { menuChannelName = null },
            title = {
                Text(
                    text = menuChannel.title,
                    fontFamily = VazirmatnFontFamily,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column {
                    Text(
                        text = bidiIsolate(menuChannel.name),
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkMuted,
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = {
                        TelegramFeedRepository.togglePinChannel(menuChannel)
                        menuChannelName = null
                    }) {
                        Text(
                            if (menuChannel.name in state.pinnedChannels) {
                                s.telegram.unpinChannel
                            } else {
                                s.telegram.pinChannel
                            },
                            fontFamily = VazirmatnFontFamily,
                        )
                    }
                    TextButton(onClick = {
                        TelegramFeedRepository.hideChannel(menuChannel)
                        menuChannelName = null
                    }) {
                        Text(s.telegram.hideChannel, fontFamily = VazirmatnFontFamily)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { menuChannelName = null }) {
                    Text(s.telegram.cancel, fontFamily = VazirmatnFontFamily)
                }
            },
        )
    }

    if (hiddenDialogOpen) {
        AlertDialog(
            onDismissRequest = { hiddenDialogOpen = false },
            title = {
                Text(
                    text = s.telegram.hiddenChannelsTitle,
                    fontFamily = VazirmatnFontFamily,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.hiddenChannelList.forEach { channel ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = channel.title,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = bidiIsolate(channel.name),
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = {
                                TelegramFeedRepository.unhideChannel(channel)
                            }) {
                                Text(
                                    s.telegram.unhideChannel,
                                    fontFamily = VazirmatnFontFamily,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { hiddenDialogOpen = false }) {
                    Text(s.telegram.cancel, fontFamily = VazirmatnFontFamily)
                }
            },
        )
    }

    if (profileSheetOpen) {
        TelegramProfileSheet(
            state = state,
            isFa = isFa,
            onDismiss = { profileSheetOpen = false },
            onImported = { profile ->
                Toast.makeText(
                    context,
                    s.telegram.importDone(profile.nickname),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }
}

@Composable
private fun FeedViewChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalSubColors.current
    Surface(
        shape = RoundedCornerShape(99.dp),
        color = if (selected) c.accent else c.surfaceElevated,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontFamily = VazirmatnFontFamily,
            color = if (selected) c.accentInk else c.inkSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun TimelineChannelLabel(
    channel: FeedChannel,
    timestampSec: Long,
    isFa: Boolean,
    onClick: (() -> Unit)?,
) {
    val c = LocalSubColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChannelAvatar(channel = channel, size = 28.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = channel.title,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = bidiIsolate(channel.name),
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (timestampSec > 0L) {
            Text(
                text = relativeLabel(timestampSec, isFa, LocalStrings.current),
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun TelegramTimeline(
    state: TelegramFeedState,
    isFa: Boolean,
    onOpenChannel: (FeedChannel) -> Unit,
) {
    val s = LocalStrings.current
    val posts = remember(state.channels, state.messages, state.hiddenChannels) {
        FeedTimeline.merge(state.channels, state.messages, state.hiddenChannels)
    }
    if (posts.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(28.dp))
            MinimalEmptyState(
                title = s.telegram.timelineEmptyTitle,
                subtitle = s.telegram.timelineEmptySubtitle,
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 124.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(posts, key = { "${it.channel.name}:${it.message.id}" }) { item ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TimelineChannelLabel(
                    channel = item.channel,
                    timestampSec = item.message.timestampSec,
                    isFa = isFa,
                    onClick = { onOpenChannel(item.channel) },
                )
                PostCard(
                    message = item.message,
                    channel = item.channel,
                    replyTarget = state.messages[item.channel.name]
                        ?.firstOrNull {
                            it.id == FeedTextParser.parse(item.message.text).replyToId
                        },
                    isFa = isFa,
                )
            }
        }
    }
}

@Composable
private fun TelegramBookmarks(
    state: TelegramFeedState,
    isFa: Boolean,
    onOpenChannel: (FeedChannel) -> Unit,
) {
    val s = LocalStrings.current
    if (state.bookmarks.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(28.dp))
            MinimalEmptyState(
                title = s.telegram.bookmarksEmptyTitle,
                subtitle = s.telegram.bookmarksEmptySubtitle,
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 124.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(
            state.bookmarks,
            key = { "${it.channelName}:${it.message.id}" },
        ) { bookmark: FeedBookmark ->
            val channel = state.channels.firstOrNull { it.name == bookmark.channelName }
                ?: FeedChannel(
                    index = -1,
                    name = bookmark.channelName,
                    displayName = bookmark.channelTitle,
                    blocks = 0,
                    lastMsgId = bookmark.message.id,
                    contentHash = 0L,
                )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TimelineChannelLabel(
                    channel = channel,
                    timestampSec = bookmark.message.timestampSec,
                    isFa = isFa,
                    onClick = if (channel.index >= 0) {
                        { onOpenChannel(channel) }
                    } else {
                        null
                    },
                )
                PostCard(
                    message = bookmark.message,
                    channel = channel,
                    replyTarget = null,
                    isFa = isFa,
                )
            }
        }
    }
}

@Composable
private fun HeaderIconButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    MachinedCard(
        modifier = Modifier
            .size(38.dp)
            .clickable(onClick = onClick),
        cornerRadius = 12.dp,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            content()
        }
    }
}

@Composable
private fun TelegramStatusLine(state: TelegramFeedState, isFa: Boolean) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val profile = state.selectedProfile
    val stats = state.stats
    val dotColor = when {
        state.loading || state.refreshing -> c.signalAmber
        state.error != null -> c.statusRed
        state.channels.isNotEmpty() -> c.statusGreen
        else -> c.inkMuted
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = when {
                state.loading || state.refreshing -> s.telegram.refreshing
                profile != null && state.channels.isNotEmpty() ->
                    "${profile.nickname} · ${s.telegram.channelsCount(state.visibleChannels.size)}"
                profile != null -> profile.nickname
                else -> s.telegram.subtitle
            },
            fontFamily = VazirmatnFontFamily,
            color = c.inkSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (stats != null && stats.resolvers.isNotEmpty()) {
            Text(
                text = "· " + s.telegram.resolversHealthy(
                    stats.healthyCount,
                    stats.resolvers.size,
                ),
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelRow(
    state: TelegramFeedState,
    channel: FeedChannel,
    isFa: Boolean,
    pinned: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val preview = state.previewOf(channel)
    val unread = state.isUnread(channel)
    val parsed = remember(preview?.id, preview?.text) {
        preview?.let { FeedTextParser.parse(it.text) }
    }
    val previewText = when {
        parsed == null -> bidiIsolate(channel.name)
        parsed.body.isNotBlank() -> parsed.body.replace('\n', ' ')
        parsed.media != null -> mediaLabel(parsed.media, s)
        else -> bidiIsolate(channel.name)
    }

    MachinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        cornerRadius = 18.dp,
        borderColor = if (unread) c.accent.copy(alpha = 0.35f) else Color.Transparent,
        borderWidth = if (unread) 1.dp else 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChannelAvatar(channel = channel, size = 46.dp)
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = channel.title,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (pinned) {
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = s.telegram.pinnedBadge,
                            fontFamily = VazirmatnFontFamily,
                            color = c.accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                    if (unread) {
                        Spacer(Modifier.width(7.dp))
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(c.accent),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = previewText,
                    fontFamily = VazirmatnFontFamily,
                    color = if (unread) c.inkSecondary else c.inkMuted,
                    fontSize = 12.sp,
                    fontWeight = if (unread) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                if (preview != null && preview.timestampSec > 0L) {
                    Text(
                        text = relativeLabel(preview.timestampSec, isFa, s),
                        fontFamily = VazirmatnFontFamily,
                        color = if (unread) c.accent else c.inkMuted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(5.dp))
                }
                ChevronEndIcon(color = c.inkMuted, size = 14.dp)
            }
        }
    }
}

@Composable
private fun ChannelSkeletonRow() {
    val c = LocalSubColors.current
    val reducedMotion = LocalReducedMotion.current
    val alpha = if (reducedMotion) {
        0.55f
    } else {
        val transition = rememberInfiniteTransition(label = "feedSkeleton")
        val animated by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.75f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "feedSkeletonAlpha",
        )
        animated
    }
    MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(c.surfaceElevated.copy(alpha = alpha)),
            )
            Spacer(Modifier.width(11.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier
                        .width(130.dp)
                        .height(13.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(c.surfaceElevated.copy(alpha = alpha)),
                )
                Box(
                    Modifier
                        .width(190.dp)
                        .height(11.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(c.surfaceElevated.copy(alpha = alpha)),
                )
            }
        }
    }
}

/** Deterministic per-channel avatar: initial on a tinted disc. */
@Composable
private fun ChannelAvatar(channel: FeedChannel, size: androidx.compose.ui.unit.Dp) {
    val c = LocalSubColors.current
    val hue = remember(channel.name) {
        val palette = listOf(
            Color(0xFF2AABEE), Color(0xFF7C6CF0), Color(0xFF3FB97F),
            Color(0xFFF0A13C), Color(0xFFE56B8C), Color(0xFF3CA6C9),
            Color(0xFF9B6CF0), Color(0xFF4C9AFF),
        )
        palette[(channel.name.hashCode() and Int.MAX_VALUE) % palette.size]
    }
    val initial = remember(channel.title) {
        channel.title.trim().firstOrNull()?.uppercase() ?: "?"
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(hue.copy(alpha = if (c.isDark) 0.22f else 0.16f))
            .border(1.dp, hue.copy(alpha = 0.35f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            fontFamily = VazirmatnFontFamily,
            color = hue,
            fontSize = (size.value * 0.42f).sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

// ---------------------------------------------------------------------
// Channel view (posts)
// ---------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramChannelView(
    state: TelegramFeedState,
    channel: FeedChannel,
    isFa: Boolean,
    onBack: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = LocalContext.current
    val messages = state.messages[channel.name].orEmpty()
    val loading = state.channelLoading == channel.name
    val listState = rememberLazyListState()
    var postQuery by rememberSaveable(channel.name) { mutableStateOf("") }
    var highlightedMessageId by rememberSaveable(channel.name) {
        mutableStateOf<Long?>(null)
    }
    var pendingReplyTargetId by rememberSaveable(channel.name) {
        mutableStateOf<Long?>(null)
    }
    val displayMessages = remember(messages, postQuery) {
        FeedPostSearch.filter(messages, postQuery)
    }

    // Newest at the bottom, like Telegram; land there on open/refresh
    // (unless a reply jump is pending).
    LaunchedEffect(channel.name, messages.size) {
        if (messages.isNotEmpty() && pendingReplyTargetId == null) {
            listState.scrollToItem(messages.lastIndex)
        }
    }

    // Reply jump: scroll to the original message and highlight it.
    LaunchedEffect(pendingReplyTargetId, displayMessages) {
        val targetId = pendingReplyTargetId ?: return@LaunchedEffect
        val index = FeedReplyTarget.indexOf(displayMessages, targetId)
        if (index >= 0) {
            listState.animateScrollToItem(index)
            highlightedMessageId = targetId
            pendingReplyTargetId = null
            delay(1_600L)
            if (highlightedMessageId == targetId) highlightedMessageId = null
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 18.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderIconButton(onClick = onBack) {
                ChevronStartIcon(color = c.inkPrimary, size = 16.dp)
            }
            Spacer(Modifier.width(11.dp))
            ChannelAvatar(channel = channel, size = 42.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = channel.title,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Same start edge as the title in RTL and LTR: no forced
                // LTR layout direction (that pushed @name to the left edge
                // in FA); bidi isolation keeps the @username itself correct.
                Text(
                    text = bidiIsolate(channel.name),
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HeaderIconButton(
                onClick = { TelegramFeedRepository.openChannel(channel) },
            ) {
                RefreshIcon(
                    color = if (loading) c.accent else c.inkPrimary,
                    size = 16.dp,
                )
            }
        }
        // Search inside this channel's loaded posts.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            SearchIcon(color = c.inkMuted, size = 15.dp)
            Box(modifier = Modifier.weight(1f)) {
                if (postQuery.isEmpty()) {
                    Text(
                        text = s.telegram.searchPostsHint,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkMuted,
                        fontSize = 12.5.sp,
                    )
                }
                BasicTextField(
                    value = postQuery,
                    onValueChange = { postQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 12.5.sp,
                    ),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (postQuery.isNotBlank()) {
                Text(
                    text = s.telegram.searchResultsCount(displayMessages.size),
                    fontFamily = VazirmatnFontFamily,
                    color = c.accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .clickable { postQuery = "" },
                    contentAlignment = Alignment.Center,
                ) {
                    CloseIcon(color = c.inkMuted, size = 13.dp)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))

        // Refresh failure over cached posts must be visible at the top,
        // never silently present old messages as current.
        AnimatedVisibility(
            visible = state.channelError != null && messages.isNotEmpty() && !loading,
            enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
            exit = shrinkVertically(tween(170, easing = FastOutSlowInEasing)) + fadeOut(tween(140)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.signalAmber.copy(alpha = if (c.isDark) 0.14f else 0.12f))
                    .border(1.dp, c.signalAmber.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = s.telegram.cachedNote,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = s.telegram.retry,
                    fontFamily = VazirmatnFontFamily,
                    color = c.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { TelegramFeedRepository.openChannel(channel) }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = loading,
            enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
            exit = shrinkVertically(tween(170, easing = FastOutSlowInEasing)) + fadeOut(tween(140)),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WavyIndeterminateProgressIndicator(
                    color = c.accent,
                    trackColor = c.surfaceElevated,
                    strokeWidth = 3.dp,
                    wavelength = 22.dp,
                    amplitude = 2.2.dp,
                )
                Text(
                    text = s.telegram.loadingPosts,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkMuted,
                    fontSize = 11.5.sp,
                )
            }
        }

        PullToRefreshBox(
            isRefreshing = loading,
            onRefresh = { TelegramFeedRepository.openChannel(channel) },
            modifier = Modifier.fillMaxSize(),
        ) {
            when {
                messages.isEmpty() && !loading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(Modifier.height(28.dp))
                        MinimalEmptyState(
                            title = s.telegram.noPostsTitle,
                            subtitle = state.channelError?.let { errorText(it, s) }
                                ?: s.telegram.noPostsSubtitle,
                        )
                        Spacer(Modifier.height(14.dp))
                        PrimaryPillButton(
                            text = s.telegram.retry,
                            onClick = { TelegramFeedRepository.openChannel(channel) },
                            modifier = Modifier.widthIn(min = 150.dp),
                        )
                    }
                }
                messages.isEmpty() -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 18.dp, end = 18.dp, top = 14.dp, bottom = 124.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(5) { PostSkeletonCard() }
                    }
                }
                else -> {
                    val zone = remember { TimeZone.getDefault() }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 18.dp, end = 18.dp, top = 14.dp, bottom = 124.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(
                            displayMessages,
                            key = { _, msg -> "${channel.name}:${msg.id}" },
                        ) { index, msg ->
                            Column(
                                Modifier.animateItem(
                                    fadeInSpec = tween(180),
                                    placementSpec = spring(
                                        dampingRatio = 0.92f,
                                        stiffness = 360f,
                                    ),
                                    fadeOutSpec = tween(140),
                                ),
                            ) {
                                val prev = displayMessages.getOrNull(index - 1)
                                if (msg.timestampSec > 0L &&
                                    (prev == null || prev.timestampSec <= 0L ||
                                        !FeedTime.sameDay(prev.timestampSec, msg.timestampSec, zone))
                                ) {
                                    DateSeparator(
                                        timestampSec = msg.timestampSec,
                                        isFa = isFa,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                }
                                PostCard(
                                    message = msg,
                                    channel = channel,
                                    replyTarget = messages.firstOrNull {
                                        it.id == FeedTextParser.parse(msg.text).replyToId
                                    },
                                    isFa = isFa,
                                    highlightQuery = postQuery.trim(),
                                    highlighted = highlightedMessageId == msg.id,
                                    onReplyClick = { replyToId ->
                                        if (FeedReplyTarget.indexOf(messages, replyToId) < 0) {
                                            Toast.makeText(
                                                context,
                                                s.telegram.replyNotLoaded,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            if (FeedReplyTarget.indexOf(
                                                    displayMessages, replyToId,
                                                ) < 0
                                            ) {
                                                postQuery = ""
                                            }
                                            pendingReplyTargetId = replyToId
                                        }
                                    },
                                )
                            }
                        }
                        if (state.channelError != null) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            c.signalAmber.copy(
                                                alpha = if (c.isDark) 0.14f else 0.12f,
                                            ),
                                        )
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = s.telegram.cachedNote,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = s.telegram.retry,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.accent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                TelegramFeedRepository.openChannel(channel)
                                            }
                                            .padding(horizontal = 6.dp, vertical = 3.dp),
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

@Composable
private fun DateSeparator(timestampSec: Long, isFa: Boolean) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val label = remember(timestampSec, isFa) {
        val nowSec = System.currentTimeMillis() / 1000L
        val zone = TimeZone.getDefault()
        when {
            FeedTime.sameDay(timestampSec, nowSec, zone) -> s.telegram.today
            FeedTime.sameDay(timestampSec, nowSec - 86_400L, zone) -> s.telegram.yesterday
            else -> SimpleDateFormat(
                "d MMM yyyy",
                if (isFa) Locale("fa") else Locale.ENGLISH,
            ).format(Date(timestampSec * 1000L))
        }
    }
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(99.dp), color = c.surfaceElevated) {
            Text(
                text = label,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PostCard(
    message: FeedMessage,
    channel: FeedChannel,
    replyTarget: FeedMessage?,
    isFa: Boolean,
    highlightQuery: String = "",
    highlighted: Boolean = false,
    onReplyClick: ((Long) -> Unit)? = null,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = LocalContext.current
    var actionsOpen by rememberSaveable(message.id) { mutableStateOf(false) }
    val parsed = remember(message.id, message.text) { FeedTextParser.parse(message.text) }
    val replyParsed = remember(replyTarget?.id, replyTarget?.text) {
        replyTarget?.let { FeedTextParser.parse(it.text) }
    }

    val highlightColor by animateColorAsState(
        targetValue = if (highlighted) {
            c.accent.copy(alpha = if (c.isDark) 0.28f else 0.18f)
        } else {
            c.surface
        },
        animationSpec = tween(350),
        label = "replyHighlight",
    )
    Box(modifier = Modifier.fillMaxWidth()) {
    MachinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = {}, onLongClick = { actionsOpen = true }),
        cornerRadius = 18.dp,
        backgroundColor = highlightColor,
        borderColor = if (highlighted) c.accent else Color.Transparent,
        borderWidth = if (highlighted) 1.dp else 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (parsed.replyToId != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.surfaceElevated)
                        .then(
                            if (parsed.replyToId != null && onReplyClick != null) {
                                Modifier.clickable {
                                    onReplyClick(parsed.replyToId)
                                }
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .height(26.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(c.accent),
                    )
                    Column {
                        Text(
                            text = s.telegram.replyLabel,
                            fontFamily = VazirmatnFontFamily,
                            color = c.accent,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        val replyBody = replyParsed?.body?.replace('\n', ' ')
                        if (!replyBody.isNullOrBlank()) {
                            Text(
                                text = replyBody,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (parsed.media != null) {
                if (parsed.mediaDownloadable) {
                    MediaDownloadBlock(parsed = parsed, isFa = isFa)
                } else {
                    MediaChip(
                        kind = parsed.media,
                        sizeBytes = parsed.mediaSizeBytes,
                        filename = parsed.mediaFilename,
                        isFa = isFa,
                    )
                }
            }

            if (parsed.body.isNotBlank()) {
                SelectionContainer {
                    Text(
                        text = highlightedBody(parsed.body, highlightQuery, c.accent.copy(alpha = 0.35f)),
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 13.5.sp,
                        lineHeight = 22.sp,
                        style = TextStyle(textDirection = TextDirection.ContentOrRtl),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "⋯",
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkMuted,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { actionsOpen = true }
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
                if (message.timestampSec > 0L) {
                    Text(
                        text = timeLabel(message.timestampSec, isFa),
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkMuted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }

    // Telegram-style anchored context menu: compact popup at the post,
    // never a full-screen dialog/sheet.
    val body = parsed.body
    val postUrl = "https://t.me/${channel.name.removePrefix("@")}/${message.id}"
    val bookmarked = TelegramFeedRepository.isBookmarked(channel.name, message.id)
    DropdownMenu(
        expanded = actionsOpen,
        onDismissRequest = { actionsOpen = false },
    ) {
        DropdownMenuItem(
            text = {
                Text(
                    if (bookmarked) s.telegram.postUnbookmark else s.telegram.postBookmark,
                    fontFamily = VazirmatnFontFamily,
                )
            },
            onClick = {
                TelegramFeedRepository.toggleBookmark(channel, message)
                Toast.makeText(
                    context,
                    if (bookmarked) s.telegram.bookmarkRemoved else s.telegram.bookmarkSaved,
                    Toast.LENGTH_SHORT,
                ).show()
                actionsOpen = false
            },
        )
        DropdownMenuItem(
            text = { Text(s.telegram.postCopy, fontFamily = VazirmatnFontFamily) },
            onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                    as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("post", body))
                Toast.makeText(context, s.telegram.postCopied, Toast.LENGTH_SHORT).show()
                actionsOpen = false
            },
        )
        DropdownMenuItem(
            text = { Text(s.telegram.postShare, fontFamily = VazirmatnFontFamily) },
            onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, body.ifBlank { postUrl })
                }
                runCatching {
                    context.startActivity(Intent.createChooser(send, s.telegram.postShare))
                }
                actionsOpen = false
            },
        )
        DropdownMenuItem(
            text = {
                Text(s.telegram.postOpenInTelegram, fontFamily = VazirmatnFontFamily)
            },
            onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(postUrl)))
                }
                actionsOpen = false
            },
        )
    }
    }
}

/** Body text with search matches highlighted (plain when no query). */
private fun highlightedBody(body: String, query: String, highlight: Color): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(body)
    return buildAnnotatedString {
        var from = 0
        while (from < body.length) {
            val idx = body.indexOf(query, from, ignoreCase = true)
            if (idx < 0) {
                append(body.substring(from))
                break
            }
            append(body.substring(from, idx))
            withStyle(SpanStyle(background = highlight)) {
                append(body.substring(idx, idx + query.length))
            }
            from = idx + query.length
        }
    }
}


/**
 * Download-on-tap media: tap the chip, bytes arrive over DNS with
 * progress; photos show inline, other files save to Downloads.
 * No auto-loading (Armin: images are last priority in the list).
 */
@Composable
private fun MediaDownloadBlock(parsed: ParsedFeedText, isFa: Boolean) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember(parsed.mediaCrc32) { mutableStateOf<Int?>(null) }
    var error by remember(parsed.mediaCrc32) { mutableStateOf<String?>(null) }
    var savedFile by remember(parsed.mediaCrc32) { mutableStateOf<File?>(null) }
    val kind = parsed.media ?: return
    val tooLarge = parsed.mediaSizeBytes > 20L * 1024 * 1024

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier.clickable(enabled = progress == null && !tooLarge) {
                error = null
                progress = 0
                scope.launch {
                    try {
                        val file = TelegramFeedRepository.downloadMedia(parsed) { done, total ->
                            progress = if (total > 0) done * 100 / total else 0
                        }
                        savedFile = file
                        if (kind != FeedMediaKind.IMAGE &&
                            kind != FeedMediaKind.STICKER &&
                            kind != FeedMediaKind.GIF
                        ) {
                            val ok = withContext(Dispatchers.IO) {
                                saveToDownloads(context, file, parsed.mediaFilename)
                            }
                            Toast.makeText(
                                context,
                                if (ok) s.telegram.mediaSaved else s.telegram.mediaFailed,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    } catch (e: Exception) {
                        error = s.telegram.mediaFailed
                    } finally {
                        progress = null
                    }
                }
            },
        ) {
            MediaChip(
                kind = kind,
                sizeBytes = parsed.mediaSizeBytes,
                filename = parsed.mediaFilename,
                isFa = isFa,
            )
        }
        Text(
            text = when {
                tooLarge -> s.telegram.mediaTooLarge
                error != null -> error!!
                progress != null -> s.telegram.mediaDownloading(progress!!)
                savedFile != null && kind == FeedMediaKind.IMAGE -> ""
                savedFile != null -> s.telegram.mediaSaved
                else -> s.telegram.mediaDownload
            },
            fontFamily = VazirmatnFontFamily,
            color = if (error != null) c.statusRed else c.inkMuted,
            fontSize = 11.sp,
        )
        val file = savedFile
        if (file != null &&
            (kind == FeedMediaKind.IMAGE || kind == FeedMediaKind.STICKER ||
                kind == FeedMediaKind.GIF)
        ) {
            val bitmap = remember(file.absolutePath, file.length()) {
                runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp)),
                )
            }
        }
    }
}

private fun saveToDownloads(
    context: android.content.Context,
    file: File,
    filename: String,
): Boolean = runCatching {
    val name = filename.ifBlank { file.name }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = context.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            values,
        ) ?: return false
        context.contentResolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { it.copyTo(out) }
        } ?: return false
        true
    } else {
        @Suppress("DEPRECATION")
        val dir = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS,
        )
        dir.mkdirs()
        file.copyTo(File(dir, name), overwrite = true)
        true
    }
}.getOrDefault(false)

@Composable
private fun MediaChip(
    kind: FeedMediaKind,
    sizeBytes: Long,
    filename: String,
    isFa: Boolean,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val label = buildString {
        append(mediaLabel(kind, s))
        if (filename.isNotBlank()) append(" · ").append(filename)
        if (sizeBytes > 0L) append(" · ").append(formatBytes(sizeBytes))
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(c.accent.copy(alpha = if (c.isDark) 0.14f else 0.10f))
            .border(1.dp, c.accent.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (kind) {
            FeedMediaKind.IMAGE, FeedMediaKind.GIF, FeedMediaKind.STICKER ->
                PhotoIcon(color = c.accent, size = 16.dp)
            FeedMediaKind.VIDEO -> VideoIcon(color = c.accent, size = 16.dp)
            FeedMediaKind.AUDIO -> AudioIcon(color = c.accent, size = 16.dp)
            FeedMediaKind.POLL -> PollIcon(color = c.accent, size = 16.dp)
            FeedMediaKind.LOCATION -> LocationIcon(color = c.accent, size = 16.dp)
            FeedMediaKind.CONTACT -> PersonIcon(color = c.accent, size = 16.dp)
            FeedMediaKind.FILE -> FileTxtIcon(color = c.accent, size = 16.dp)
        }
        Text(
            text = label,
            fontFamily = VazirmatnFontFamily,
            color = c.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PostSkeletonCard() {
    val c = LocalSubColors.current
    val reducedMotion = LocalReducedMotion.current
    val alpha = if (reducedMotion) {
        0.55f
    } else {
        val transition = rememberInfiniteTransition(label = "postSkeleton")
        val animated by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.75f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "postSkeletonAlpha",
        )
        animated
    }
    MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(0.92f)
                    .height(13.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(c.surfaceElevated.copy(alpha = alpha)),
            )
            Box(
                Modifier
                    .fillMaxWidth(0.78f)
                    .height(13.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(c.surfaceElevated.copy(alpha = alpha)),
            )
            Box(
                Modifier
                    .fillMaxWidth(0.45f)
                    .height(13.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(c.surfaceElevated.copy(alpha = alpha)),
            )
        }
    }
}

// ---------------------------------------------------------------------
// Profile sheet (picker + import)
// ---------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramProfileSheet(
    state: TelegramFeedState,
    isFa: Boolean,
    onDismiss: () -> Unit,
    onImported: (FeedProfile) -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var importText by rememberSaveable { mutableStateOf("") }
    var importError by rememberSaveable { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.sheetSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = s.telegram.profileLabel,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = s.telegram.subtitle,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkMuted,
                    fontSize = 12.sp,
                )
            }

            if (state.profiles.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.profiles, key = { it.id }) { profile ->
                        val selected = profile.id == state.selectedProfile?.id
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .clickable {
                                    TelegramFeedRepository.selectProfile(profile)
                                    onDismiss()
                                },
                            shape = RoundedCornerShape(99.dp),
                            color = if (selected) c.accent else c.surfaceElevated,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (selected) c.accent else c.hairline,
                            ),
                        ) {
                            Text(
                                text = profile.nickname,
                                fontFamily = VazirmatnFontFamily,
                                color = if (selected) c.accentInk else c.inkPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.profiles.forEach { profile ->
                        val selected = profile.id == state.selectedProfile?.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (selected) {
                                        c.accent.copy(alpha = if (c.isDark) 0.13f else 0.09f)
                                    } else {
                                        c.surface
                                    },
                                )
                                .clickable {
                                    TelegramFeedRepository.selectProfile(profile)
                                    onDismiss()
                                }
                                .padding(horizontal = 13.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.nickname,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                CompositionLocalProvider(
                                    LocalLayoutDirection provides LayoutDirection.Ltr,
                                ) {
                                    Text(
                                        text = profile.domain,
                                        fontFamily = VazirmatnFontFamily,
                                        color = c.inkMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Start,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            Text(
                                text = if (profile.imported) {
                                    s.telegram.importedProfile
                                } else {
                                    s.telegram.defaultProfile
                                },
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (profile.imported) {
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            TelegramFeedRepository
                                                .removeImportedProfile(profile)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TrashIcon(color = c.statusRed, size = 15.dp)
                                }
                            }
                        }
                    }
                }
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = s.telegram.importTitle,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = s.telegram.importDesc,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkMuted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
                MachinedCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 13.dp) {
                    Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        if (importText.isEmpty()) {
                            Text(
                                text = s.telegram.importHint,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 12.5.sp,
                            )
                        }
                        BasicTextField(
                            value = importText,
                            onValueChange = {
                                importText = it
                                importError = false
                            },
                            singleLine = false,
                            maxLines = 3,
                            textStyle = TextStyle(
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 12.5.sp,
                                textDirection = TextDirection.Ltr,
                            ),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 20.dp),
                        )
                    }
                }
                AnimatedVisibility(
                    visible = importError,
                    enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) +
                        fadeIn(tween(200)),
                    exit = shrinkVertically(tween(170, easing = FastOutSlowInEasing)) +
                        fadeOut(tween(140)),
                ) {
                    Text(
                        text = s.telegram.importInvalid,
                        fontFamily = VazirmatnFontFamily,
                        color = c.statusRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                PrimaryPillButton(
                    text = s.telegram.importBtn,
                    onClick = {
                        val parsed = app.subscanner.android.core.FeedUriParser
                            .parse(importText)
                        if (parsed == null ||
                            !TelegramFeedRepository.importProfile(importText)
                        ) {
                            importError = true
                        } else {
                            onImported(parsed)
                            importText = ""
                            onDismiss()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------
// Labels / formatting
// ---------------------------------------------------------------------

private fun errorText(error: FeedError, s: Strings): String = when (error) {
    is FeedError.DaemonMissing -> s.telegram.errorDaemonMissing
    is FeedError.DaemonDied -> s.telegram.errorDaemonDied
    is FeedError.Timeout -> s.telegram.errorTimeout
    is FeedError.Remote -> s.telegram.errorRemote
}

private fun mediaLabel(kind: FeedMediaKind, s: Strings): String = when (kind) {
    FeedMediaKind.IMAGE -> s.telegram.mediaPhoto
    FeedMediaKind.VIDEO -> s.telegram.mediaVideo
    FeedMediaKind.FILE -> s.telegram.mediaFile
    FeedMediaKind.AUDIO -> s.telegram.mediaAudio
    FeedMediaKind.STICKER -> s.telegram.mediaSticker
    FeedMediaKind.GIF -> s.telegram.mediaGif
    FeedMediaKind.POLL -> s.telegram.mediaPoll
    FeedMediaKind.CONTACT -> s.telegram.mediaContact
    FeedMediaKind.LOCATION -> s.telegram.mediaLocation
}

private fun relativeLabel(timestampSec: Long, isFa: Boolean, s: Strings): String {
    val nowSec = System.currentTimeMillis() / 1000L
    return when (val rel = FeedTime.relative(timestampSec, nowSec)) {
        is RelativeTime.Now -> s.telegram.timeNow
        is RelativeTime.Minutes -> s.telegram.timeMinutes(rel.value)
        is RelativeTime.Hours -> s.telegram.timeHours(rel.value)
        is RelativeTime.Days -> s.telegram.timeDays(rel.value)
        is RelativeTime.Absolute -> SimpleDateFormat(
            "d MMM",
            if (isFa) Locale("fa") else Locale.ENGLISH,
        ).format(Date(timestampSec * 1000L))
    }
}

private fun timeLabel(timestampSec: Long, isFa: Boolean): String =
    SimpleDateFormat(
        "HH:mm",
        if (isFa) Locale("fa") else Locale.ENGLISH,
    ).format(Date(timestampSec * 1000L))

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
