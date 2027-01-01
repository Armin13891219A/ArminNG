package app.subscanner.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.widget.VideoView
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TextButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedError
import app.subscanner.android.core.FeedMediaKind
import app.subscanner.android.core.FeedMessage
import app.subscanner.android.core.FeedAvatarKey
import app.subscanner.android.core.FeedBookmark
import app.subscanner.android.core.FeedGlobalSearch
import app.subscanner.android.core.ImportDetector
import app.subscanner.android.core.TelegramTranslate
import app.subscanner.android.scan.ScanManager
import app.subscanner.android.core.FeedPostSearch
import app.subscanner.android.core.FeedSearchMessageHit
import app.subscanner.android.core.FeedRichText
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
import app.subscanner.android.ui.components.BookmarkIcon
import app.subscanner.android.ui.components.ChevronEndIcon
import app.subscanner.android.ui.components.CopyIcon
import app.subscanner.android.ui.components.ShareIcon
import app.subscanner.android.ui.components.SlidersIcon
import app.subscanner.android.ui.components.ChevronStartIcon
import app.subscanner.android.ui.components.CloseIcon
import app.subscanner.android.ui.components.FileTxtIcon
import app.subscanner.android.ui.components.GlobeIcon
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
    var pendingJumpMessageId by rememberSaveable { mutableStateOf<Long?>(null) }
    // Hoisted so Back from a channel returns to the All timeline at
    // the exact scroll position (1.5.1).
    val timelineListState = rememberSaveable(
        saver = androidx.compose.foundation.lazy.LazyListState.Saver,
    ) { androidx.compose.foundation.lazy.LazyListState() }

    LaunchedEffect(Unit) {
        TelegramFeedRepository.ensureLoaded(context)
        // Widget tap target: channel:<name> opens that channel here;
        // "timeline" is consumed by the channel list view switch.
        val pending = TelegramFeedRepository.pendingWidgetOpen
        if (pending != null && pending.startsWith("channel:")) {
            TelegramFeedRepository.pendingWidgetOpen = null
            val name = pending.removePrefix("channel:")
            openChannelName = name
            state.channels.firstOrNull { it.name == name }?.let {
                TelegramFeedRepository.openChannel(it)
            }
        }
    }
    // Channels may arrive after the widget tap (cold start cache load).
    LaunchedEffect(state.channels) {
        val pending = TelegramFeedRepository.pendingWidgetOpen
        if (pending != null && pending.startsWith("channel:")) {
            val name = pending.removePrefix("channel:")
            val ch = state.channels.firstOrNull { it.name == name }
            if (ch != null) {
                TelegramFeedRepository.pendingWidgetOpen = null
                openChannelName = name
                TelegramFeedRepository.openChannel(ch)
            }
        }
    }
    DisposableEffect(Unit) {
        TelegramFeedRepository.setTelegramTabOpen(true)
        onDispose { TelegramFeedRepository.setTelegramTabOpen(false) }
    }

    val openChannel = state.channels.firstOrNull { it.name == openChannelName }
    BackHandler(enabled = openChannel != null) { openChannelName = null }

    // AMOLED pure-black for the Telegram tab only (1.5.2, opt-in):
    // override the color tokens for this subtree, accent preserved.
    val baseColors = LocalSubColors.current
    val telegramColors = if (state.amoledBlack) {
        baseColors.copy(
            isDark = true,
            canvas = Color.Black,
            surface = Color(0xFF050505),
            sheetSurface = Color(0xFF0A0A0A),
            surfaceElevated = Color(0xFF111111),
            dockSurface = Color(0xFF0A0A0A),
            hairline = Color(0xFF262626),
            inkPrimary = Color.White,
            inkSecondary = Color(0xFFD6D6D6),
            inkMuted = Color(0xFF9A9A9A),
            chipMuted = Color(0xFF1A1A1A),
            activeNavBg = Color(0xFF1A1A1A),
            consoleBg = Color.Black,
            mapSurface = Color(0xFF0A0A0A),
        )
    } else {
        baseColors
    }

    CompositionLocalProvider(LocalSubColors provides telegramColors) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                if (state.amoledBlack) Color.Black else Color.Transparent,
            ),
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
                    timelineListState = timelineListState,
                    onOpenChannel = { ch ->
                        pendingJumpMessageId = null
                        openChannelName = ch.name
                        TelegramFeedRepository.openChannel(ch)
                    },
                    onOpenMessage = { ch, messageId ->
                        pendingJumpMessageId = messageId
                        openChannelName = ch.name
                        TelegramFeedRepository.openChannel(ch)
                    },
                )
            } else {
                // Swipe between visible channels (1.5.4): horizontal
                // drag past a threshold moves to prev/next; vertical
                // post scroll, long-press menu and media taps are
                // unaffected (horizontal slop only).
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(channel.name, state.visibleChannels, isFa) {
                            var dragPx = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { dragPx = 0f },
                                onHorizontalDrag = { change, amount ->
                                    dragPx += amount
                                    change.consume()
                                },
                                onDragEnd = {
                                    val visible = state.visibleChannels
                                    val current = visible.indexOfFirst {
                                        it.name == channel.name
                                    }
                                    val target =
                                        app.subscanner.android.core
                                            .FeedChannelSwipe.targetIndex(
                                                current = current,
                                                count = visible.size,
                                                dragPx = dragPx,
                                                thresholdPx = 72.dp.toPx(),
                                                rtl = isFa,
                                            )
                                    if (target >= 0) {
                                        val next = visible[target]
                                        pendingJumpMessageId = null
                                        openChannelName = next.name
                                        TelegramFeedRepository.openChannel(next)
                                    }
                                    dragPx = 0f
                                },
                                onDragCancel = { dragPx = 0f },
                            )
                        },
                ) {
                    TelegramChannelView(
                        state = state,
                        channel = channel,
                        isFa = isFa,
                        jumpToMessageId = pendingJumpMessageId,
                        onJumpConsumed = { pendingJumpMessageId = null },
                        onBack = { openChannelName = null },
                    )
                }
            }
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
    timelineListState: androidx.compose.foundation.lazy.LazyListState,
    onOpenChannel: (FeedChannel) -> Unit,
    onOpenMessage: (FeedChannel, Long) -> Unit = { _, _ -> },
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var profileSheetOpen by rememberSaveable { mutableStateOf(false) }
    var displaySheetOpen by rememberSaveable { mutableStateOf(false) }

    var menuChannelName by rememberSaveable { mutableStateOf<String?>(null) }
    var hiddenDialogOpen by rememberSaveable { mutableStateOf(false) }
    var feedView by rememberSaveable { mutableStateOf("channels") }
    LaunchedEffect(Unit) {
        if (TelegramFeedRepository.pendingWidgetOpen == "timeline") {
            TelegramFeedRepository.pendingWidgetOpen = null
            feedView = "timeline"
        }
    }
    var debouncedQuery by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        delay(250L)
        debouncedQuery = query
    }
    val searchResults = remember(
        state.channels, state.hiddenChannels, state.messages,
        state.bookmarks, debouncedQuery,
    ) {
        FeedGlobalSearch.search(
            channels = state.channels,
            hidden = state.hiddenChannels,
            messages = state.messages,
            bookmarks = state.bookmarks,
            query = debouncedQuery,
        )
    }
    val searching = feedView == "channels" && debouncedQuery.isNotBlank()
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
                        onClick = { displaySheetOpen = true },
                    ) {
                        SlidersIcon(color = c.inkPrimary, size = 17.dp)
                    }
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
                        listState = timelineListState,
                        onOpenMessage = onOpenMessage,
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
                searching && searchResults.isEmpty -> {
                    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                        Spacer(Modifier.height(28.dp))
                        MinimalEmptyState(
                            title = s.telegram.noResultsTitle,
                            subtitle = s.telegram.noResultsSubtitle,
                        )
                    }
                }
                searching -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 18.dp, end = 18.dp, top = 8.dp, bottom = 124.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (searchResults.channels.isNotEmpty()) {
                            item(key = "search-channels-header") {
                                Text(
                                    text = s.telegram.searchChannelsSection,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                                )
                            }
                            items(searchResults.channels, key = { "ch:" + it.name }) { channel ->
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
                        if (searchResults.messages.isNotEmpty()) {
                            item(key = "search-messages-header") {
                                Text(
                                    text = s.telegram.searchMessagesSection,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(start = 4.dp, top = 6.dp),
                                )
                            }
                            items(
                                searchResults.messages,
                                key = { "msg:" + it.channel.name + ":" + it.message.id },
                            ) { hit ->
                                SearchMessageRow(
                                    state = state,
                                    hit = hit,
                                    query = debouncedQuery,
                                    isFa = isFa,
                                    onClick = {
                                        if (hit.channel.index >= 0) {
                                            onOpenMessage(hit.channel, hit.message.id)
                                        }
                                    },
                                )
                            }
                        }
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
                        TelegramFeedRepository.toggleNotifyChannel(menuChannel)
                        menuChannelName = null
                    }) {
                        Text(
                            if (menuChannel.name in state.notifyChannels) {
                                s.telegram.notifyOffChannel
                            } else {
                                s.telegram.notifyOnChannel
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

    if (displaySheetOpen) {
        TelegramDisplaySheet(
            state = state,
            onDismiss = { displaySheetOpen = false },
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
    avatarPath: String? = null,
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
        ChannelAvatar(channel = channel, size = 28.dp, avatarPath = avatarPath)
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
    listState: androidx.compose.foundation.lazy.LazyListState,
    onOpenMessage: (FeedChannel, Long) -> Unit,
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
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 124.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(posts, key = { "${it.channel.name}:${it.message.id}" }) { item ->
            // Instagram-like card: post text on top, channel identity
            // stacked at the bottom-left (see PostCard footer).
            PostCard(
                message = item.message,
                channel = item.channel,
                replyTarget = state.messages[item.channel.name]
                    ?.firstOrNull {
                        it.id == FeedTextParser.parse(item.message.text).replyToId
                    },
                isFa = isFa,
                fontSizeSp = state.postFontSizeSp,
                bubbleStyle = state.bubbleStyle,
                translateReady = state.translateEnabled &&
                    state.translatePackState == "ready",
                footerChannel = item.channel,
                footerAvatarPath = state.avatars[FeedAvatarKey.of(item.channel.name)],
                // Tap anywhere except media/links: open the channel
                // scrolled to this exact post (highlighted); Back
                // returns here with scroll preserved (1.5.1).
                onCardClick = { onOpenMessage(item.channel, item.message.id) },
                onFooterChannelClick = {
                    onOpenMessage(item.channel, item.message.id)
                },
            )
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
                    avatarPath = state.avatars[FeedAvatarKey.of(channel.name)],
                )
                PostCard(
                    message = bookmark.message,
                    channel = channel,
                    replyTarget = null,
                    isFa = isFa,
                    fontSizeSp = state.postFontSizeSp,
                    bubbleStyle = state.bubbleStyle,
                    translateReady = state.translateEnabled &&
                        state.translatePackState == "ready",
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
        // Which transport is carrying the feed (direct bank DNS /
        // network recursive DNS / DoH) — subtle, one word.
        val transportLabel = when (state.transport) {
            "direct" -> s.telegram.transportDirect
            "system" -> s.telegram.transportSystem
            "doh" -> s.telegram.transportDoh
            else -> null
        }
        if (transportLabel != null && state.channels.isNotEmpty()) {
            Text(
                text = "· $transportLabel",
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
            ChannelAvatar(
                channel = channel,
                size = 46.dp,
                avatarPath = state.avatars[FeedAvatarKey.of(channel.name)],
            )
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
                    if (channel.name in state.notifyChannels) {
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = s.telegram.notifyBadge,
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
private fun SearchMessageRow(
    state: TelegramFeedState,
    hit: FeedSearchMessageHit,
    query: String,
    isFa: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    MachinedCard(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        cornerRadius = 18.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            ChannelAvatar(
                channel = hit.channel,
                size = 42.dp,
                avatarPath = state.avatars[FeedAvatarKey.of(hit.channel.name)],
            )
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = hit.channel.title,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hit.bookmarked) {
                        Spacer(Modifier.width(6.dp))
                        BookmarkIcon(color = c.accent, size = 12.dp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = relativeLabel(hit.message.timestampSec, isFa, s),
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkMuted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = highlightedSnippet(hit.snippet, query, c.accent),
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Snippet with every query occurrence highlighted (case-insensitive). */
private fun highlightedSnippet(
    snippet: String,
    query: String,
    accent: Color,
): androidx.compose.ui.text.AnnotatedString {
    val q = query.trim().removePrefix("@")
    if (q.isEmpty()) return buildAnnotatedString { append(snippet) }
    return buildAnnotatedString {
        var from = 0
        while (from < snippet.length) {
            val idx = snippet.indexOf(q, from, ignoreCase = true)
            if (idx < 0) {
                append(snippet.substring(from))
                break
            }
            append(snippet.substring(from, idx))
            withStyle(
                SpanStyle(
                    background = accent.copy(alpha = 0.35f),
                    fontWeight = FontWeight.Bold,
                ),
            ) { append(snippet.substring(idx, idx + q.length)) }
            from = idx + q.length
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

/**
 * Channel avatar: the real profile picture when downloaded/cached,
 * otherwise a deterministic initial on a tinted disc.
 */
@Composable
private fun ChannelAvatar(
    channel: FeedChannel,
    size: androidx.compose.ui.unit.Dp,
    avatarPath: String? = null,
) {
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
    val bitmap = remember(avatarPath) {
        avatarPath?.let { path ->
            runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
        }
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(hue.copy(alpha = if (c.isDark) 0.22f else 0.16f))
            .border(1.dp, hue.copy(alpha = 0.35f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = channel.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = initial,
                fontFamily = VazirmatnFontFamily,
                color = hue,
                fontSize = (size.value * 0.42f).sp,
                fontWeight = FontWeight.Bold,
            )
        }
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
    jumpToMessageId: Long? = null,
    onJumpConsumed: () -> Unit = {},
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
    // Global-search jump: reuse the reply-jump scroll+highlight.
    LaunchedEffect(channel.name, jumpToMessageId) {
        if (jumpToMessageId != null) {
            postQuery = ""
            pendingReplyTargetId = jumpToMessageId
        }
    }
    var galleryOpen by rememberSaveable(channel.name) { mutableStateOf(false) }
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
            onJumpConsumed()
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
            ChannelAvatar(
                channel = channel,
                size = 42.dp,
                avatarPath = state.avatars[FeedAvatarKey.of(channel.name)],
            )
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
            HeaderIconButton(onClick = { galleryOpen = true }) {
                PhotoIcon(color = c.inkPrimary, size = 16.dp)
            }
            Spacer(Modifier.width(8.dp))
            HeaderIconButton(
                onClick = { TelegramFeedRepository.openChannel(channel) },
            ) {
                RefreshIcon(
                    color = if (loading) c.accent else c.inkPrimary,
                    size = 16.dp,
                )
            }
        }
        if (galleryOpen) {
            TelegramGallerySheet(
                channel = channel,
                onDismiss = { galleryOpen = false },
            )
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
                                    fontSizeSp = state.postFontSizeSp,
                                    bubbleStyle = state.bubbleStyle,
                                    translateReady = state.translateEnabled &&
                                        state.translatePackState == "ready",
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
    fontSizeSp: Float = 13.5f,
    bubbleStyle: String = "card",
    /** All-timeline footer: channel identity under the post text. */
    footerChannel: FeedChannel? = null,
    footerAvatarPath: String? = null,
    onFooterChannelClick: (() -> Unit)? = null,
    /** Timeline tap: open channel at this post. Null in channel view. */
    onCardClick: (() -> Unit)? = null,
    /** Offline translation ready (enabled + packs downloaded). */
    translateReady: Boolean = false,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var actionsOpen by rememberSaveable(message.id) { mutableStateOf(false) }
    // Selection mode is opt-in per post (menu -> Select text). Default
    // state is NOT system-selectable, so long-press opens only our
    // menu — never the Android selection toolbar alongside it.
    var selecting by rememberSaveable(message.id) { mutableStateOf(false) }
    var linkMenuUrl by rememberSaveable(message.id) { mutableStateOf<String?>(null) }
    // Offline translation result under the original (1.5.2).
    var translatedText by remember(message.id) { mutableStateOf<String?>(null) }
    var translating by remember(message.id) { mutableStateOf(false) }
    val postScope = rememberCoroutineScope()
    val parsed = remember(message.id, message.text) { FeedTextParser.parse(message.text) }
    val replyParsed = remember(replyTarget?.id, replyTarget?.text) {
        replyTarget?.let { FeedTextParser.parse(it.text) }
    }
    // «Add to app as config» shows only when the post actually
    // contains config links (any channel, 1.5.2).
    val hasConfigLinks = remember(message.id, parsed.body) {
        parsed.body.isNotBlank() &&
            ImportDetector.detect(parsed.body).configLines.isNotEmpty()
    }
    BackHandler(enabled = selecting) { selecting = false }

    val bubbleColor = when (bubbleStyle) {
        "flat" -> c.surfaceElevated
        "accent" -> c.accent.copy(alpha = if (c.isDark) 0.13f else 0.09f)
        else -> c.surface
    }
    val highlightColor by animateColorAsState(
        targetValue = if (highlighted) {
            c.accent.copy(alpha = if (c.isDark) 0.28f else 0.18f)
        } else {
            bubbleColor
        },
        animationSpec = tween(350),
        label = "replyHighlight",
    )
    // Card bounds in window coordinates, for anchoring the menu.
    var cardLeft by remember { mutableStateOf(0) }
    var cardTop by remember { mutableStateOf(0) }
    var cardWidth by remember { mutableStateOf(0) }
    var cardHeight by remember { mutableStateOf(0) }

    fun openMenu() {
        if (selecting) return
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        actionsOpen = true
    }

    Box(modifier = Modifier.fillMaxWidth()) {
    MachinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                val pos = coords.positionInWindow()
                cardLeft = pos.x.toInt()
                cardTop = pos.y.toInt()
                cardWidth = coords.size.width
                cardHeight = coords.size.height
            }
            .combinedClickable(
                onClick = {
                    if (selecting) selecting = false else onCardClick?.invoke()
                },
                onLongClick = { openMenu() },
            ),
        cornerRadius = if (bubbleStyle == "flat") 10.dp else 18.dp,
        backgroundColor = highlightColor,
        borderColor = when {
            highlighted || selecting -> c.accent
            bubbleStyle == "accent" -> c.accent.copy(alpha = 0.35f)
            else -> Color.Transparent
        },
        borderWidth = if (highlighted || selecting || bubbleStyle == "accent") 1.dp else 0.dp,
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
                            if (onReplyClick != null) {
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
                    // Never a silent no-op tap (1.5.1): explain why this
                    // media cannot download over DNS.
                    val ctx = LocalContext.current
                    val strings = LocalStrings.current
                    Box(
                        modifier = Modifier.clickable {
                            Toast.makeText(
                                ctx,
                                strings.telegram.mediaUnavailable,
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                    ) {
                        MediaChip(
                            kind = parsed.media,
                            sizeBytes = parsed.mediaSizeBytes,
                            filename = parsed.mediaFilename,
                            isFa = isFa,
                        )
                    }
                }
            }

            parsed.albumMedia.forEach { item ->
                if (item.mediaDownloadable) {
                    MediaDownloadBlock(parsed = item, isFa = isFa)
                } else if (item.media != null) {
                    MediaChip(
                        kind = item.media,
                        sizeBytes = item.mediaSizeBytes,
                        filename = item.mediaFilename,
                        isFa = isFa,
                    )
                }
            }

            if (parsed.body.isNotBlank()) {
                if (selecting) {
                    // Only this post becomes system-selectable, with
                    // handles + the system copy toolbar, like Telegram.
                    SelectionContainer {
                        RichPostText(
                            body = parsed.body,
                            highlightQuery = highlightQuery,
                            fontSizeSp = fontSizeSp,
                            selectable = true,
                            onLinkClick = {},
                            onLongPress = {},
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = s.telegram.selectingText,
                            fontFamily = VazirmatnFontFamily,
                            color = c.accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(c.accent.copy(alpha = 0.14f))
                                .clickable { selecting = false },
                            contentAlignment = Alignment.Center,
                        ) {
                            CloseIcon(color = c.accent, size = 13.dp)
                        }
                    }
                } else {
                    RichPostText(
                        body = parsed.body,
                        highlightQuery = highlightQuery,
                        fontSizeSp = fontSizeSp,
                        selectable = false,
                        onLinkClick = { url -> linkMenuUrl = url },
                        onLongPress = { openMenu() },
                    )
                }
            }

            if (translating || translatedText != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(c.hairline.copy(alpha = 0.7f)),
                )
                Text(
                    text = if (translating) {
                        s.telegram.postTranslating
                    } else {
                        s.telegram.postTranslatedLabel
                    },
                    fontFamily = VazirmatnFontFamily,
                    color = c.accent,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                translatedText?.let { translated ->
                    Text(
                        text = translated,
                        fontFamily = VazirmatnFontFamily,
                        color = c.inkSecondary,
                        fontSize = fontSizeSp.sp,
                    )
                }
            }

            if (footerChannel != null) {
                // All-timeline footer (Armin): post text on top, then
                // relative time small at the bottom-LEFT and the
                // channel profile pic + name stacked vertically at
                // the bottom-RIGHT. Explicit LTR row so FA/RTL and
                // EN/LTR both render exactly this, never flipped.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(c.hairline.copy(alpha = 0.7f)),
                )
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Ltr,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.Start,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "⋯",
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkMuted,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { openMenu() }
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                            if (message.timestampSec > 0L) {
                                Text(
                                    text = relativeLabel(
                                        message.timestampSec,
                                        isFa,
                                        s,
                                    ),
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.inkMuted,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .then(
                                    if (onFooterChannelClick != null) {
                                        Modifier.clickable {
                                            onFooterChannelClick()
                                        }
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            ChannelAvatar(
                                channel = footerChannel,
                                size = 34.dp,
                                avatarPath = footerAvatarPath,
                            )
                            Text(
                                text = footerChannel.title,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.End,
                            )
                        }
                    }
                }
            } else {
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
                            .clickable { openMenu() }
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
    }

    if (actionsOpen) {
        val body = parsed.body
        val postUrl = "https://t.me/${channel.name.removePrefix("@")}/${message.id}"
        val bookmarked = TelegramFeedRepository.isBookmarked(channel.name, message.id)
        PostContextMenu(
            cardLeft = cardLeft,
            cardTop = cardTop,
            cardWidth = cardWidth,
            cardHeight = cardHeight,
            onDismiss = { actionsOpen = false },
            items = buildList {
                add(PostMenuItem(
                    label = if (bookmarked) {
                        s.telegram.postUnbookmark
                    } else {
                        s.telegram.postBookmark
                    },
                    icon = { BookmarkIcon(color = c.accent, filled = bookmarked, size = 19.dp) },
                ) {
                    TelegramFeedRepository.toggleBookmark(channel, message)
                    Toast.makeText(
                        context,
                        if (bookmarked) s.telegram.bookmarkRemoved else s.telegram.bookmarkSaved,
                        Toast.LENGTH_SHORT,
                    ).show()
                })
                add(PostMenuItem(
                    label = s.telegram.postCopy,
                    icon = { CopyIcon(color = c.inkSecondary, size = 19.dp) },
                ) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                        as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("post", body))
                    Toast.makeText(context, s.telegram.postCopied, Toast.LENGTH_SHORT).show()
                })
                add(PostMenuItem(
                    label = s.telegram.postSelectText,
                    icon = {
                        Text(
                            text = "T",
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkSecondary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    },
                ) {
                    selecting = true
                })
                add(PostMenuItem(
                    label = s.telegram.postShare,
                    icon = { ShareIcon(color = c.inkSecondary, size = 19.dp) },
                ) {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, body.ifBlank { postUrl })
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(send, s.telegram.postShare))
                    }
                })
                add(PostMenuItem(
                    label = s.telegram.postOpenInTelegram,
                    icon = { TelegramPlaneIcon(color = c.inkSecondary, size = 19.dp) },
                ) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(postUrl)))
                    }
                })
                if (translateReady && body.isNotBlank()) {
                    add(
                        PostMenuItem(
                            label = s.telegram.postTranslate,
                            icon = {
                                Text(
                                    text = "文",
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.accent,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            },
                        ) {
                            translating = true
                            postScope.launch {
                                val result = TelegramTranslate.translate(body)
                                translating = false
                                if (result != null) {
                                    translatedText = result
                                } else {
                                    Toast.makeText(
                                        context,
                                        s.telegram.postTranslateFailed,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        },
                    )
                }
                if (hasConfigLinks) {
                    add(
                        PostMenuItem(
                            label = s.telegram.addAsConfig,
                            icon = { TelegramPlaneIcon(color = c.accent, size = 19.dp) },
                        ) {
                            ScanManager.importConfigsFromPost(body) { added, dup ->
                                Toast.makeText(
                                    context,
                                    if (added == 0 && dup == 0) {
                                        s.telegram.addAsConfigNone
                                    } else {
                                        s.telegram.addAsConfigDone(added, dup)
                                    },
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        },
                    )
                }
            },
        )
    }

    val linkUrl = linkMenuUrl
    if (linkUrl != null) {
        PostContextMenu(
            cardLeft = cardLeft,
            cardTop = cardTop,
            cardWidth = cardWidth,
            cardHeight = cardHeight,
            onDismiss = { linkMenuUrl = null },
            items = listOf(
                PostMenuItem(
                    label = s.telegram.linkOpenBrowser,
                    icon = { GlobeIcon(color = c.accent, size = 19.dp) },
                ) {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(linkUrl)),
                        )
                    }
                },
                PostMenuItem(
                    label = s.telegram.linkCopy,
                    icon = { CopyIcon(color = c.inkSecondary, size = 19.dp) },
                ) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                        as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("link", linkUrl))
                    Toast.makeText(
                        context, s.telegram.linkCopied, Toast.LENGTH_SHORT,
                    ).show()
                },
            ),
        )
    }
    }
}

private class PostMenuItem(
    val label: String,
    val icon: @Composable () -> Unit,
    val onClick: () -> Unit,
)

/**
 * Telegram-like anchored context menu: themed surface, icon+label
 * rows, smooth scale/fade in, positioned at the post and clamped to
 * the screen — opening upward when there is no room below.
 */
@Composable
private fun PostContextMenu(
    cardLeft: Int,
    cardTop: Int,
    cardWidth: Int,
    cardHeight: Int,
    onDismiss: () -> Unit,
    items: List<PostMenuItem>,
) {
    val c = LocalSubColors.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val reducedMotion = LocalReducedMotion.current
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = if (reducedMotion) {
            tween(0)
        } else {
            spring(dampingRatio = 0.82f, stiffness = 520f)
        },
        label = "postMenuIn",
    )
    // Estimated menu height decides the opening direction (and the
    // transform origin); the position provider clamps precisely.
    val estMenuHeightPx = with(density) { (items.size * 52 + 16).dp.roundToPx() }
    val marginPx = with(density) { 12.dp.roundToPx() }
    val screenHeightPx = with(density) {
        androidx.compose.ui.platform.LocalConfiguration.current
            .screenHeightDp.dp.roundToPx()
    }
    val opensUp = cardTop + marginPx + estMenuHeightPx > screenHeightPx - marginPx &&
        cardTop + cardHeight - estMenuHeightPx >= marginPx

    val provider = remember(cardLeft, cardTop, cardWidth, cardHeight, opensUp) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val menuW = popupContentSize.width
                val menuH = popupContentSize.height
                // Align to the post's start edge (right in RTL).
                val startX = if (layoutDirection == LayoutDirection.Rtl) {
                    cardLeft + cardWidth - menuW
                } else {
                    cardLeft
                }
                val x = startX.coerceIn(
                    marginPx,
                    maxOf(marginPx, windowSize.width - menuW - marginPx),
                )
                val y = if (opensUp) {
                    cardTop + cardHeight - menuH - marginPx
                } else {
                    cardTop + marginPx
                }.coerceIn(
                    marginPx,
                    maxOf(marginPx, windowSize.height - menuH - marginPx),
                )
                return IntOffset(x, y)
            }
        }
    }

    Popup(
        popupPositionProvider = provider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = c.sheetSurface,
            shadowElevation = 14.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, c.hairline),
            modifier = Modifier
                .widthIn(min = 232.dp, max = 280.dp)
                .graphicsLayer {
                    val scale = 0.88f + 0.12f * progress
                    scaleX = scale
                    scaleY = scale
                    alpha = progress.coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(
                        pivotFractionX = if (layoutDirection == LayoutDirection.Rtl) {
                            0.92f
                        } else {
                            0.08f
                        },
                        pivotFractionY = if (opensUp) 0.96f else 0.04f,
                    )
                },
        ) {
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                items.forEachIndexed { index, item ->
                    if (index > 0) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .height(1.dp)
                                .background(c.hairline.copy(alpha = 0.6f)),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onDismiss()
                                item.onClick()
                            }
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(13.dp),
                    ) {
                        Box(
                            modifier = Modifier.size(22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            item.icon()
                        }
                        Text(
                            text = item.label,
                            fontFamily = VazirmatnFontFamily,
                            color = c.inkPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Rich post body: markdown links, bare URLs, @mentions (t.me),
 * #hashtags, bold/italic/strike/code — with search highlighting
 * overlaid on the rendered text. Not system-selectable unless
 * [selectable] (selection mode), so long-press never summons the
 * Android selection toolbar in the default state.
 */
@Composable
private fun RichPostText(
    body: String,
    highlightQuery: String,
    fontSizeSp: Float,
    selectable: Boolean,
    onLinkClick: (String) -> Unit,
    onLongPress: () -> Unit,
) {
    val c = LocalSubColors.current
    val annotated = remember(body, highlightQuery, c.accent, c.surfaceElevated) {
        buildRichAnnotated(body, highlightQuery, c.accent, c.surfaceElevated)
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = annotated,
        fontFamily = VazirmatnFontFamily,
        color = c.inkPrimary,
        fontSize = fontSizeSp.sp,
        lineHeight = (fontSizeSp * 1.63f).sp,
        style = TextStyle(textDirection = TextDirection.ContentOrRtl),
        onTextLayout = { layout = it },
        modifier = if (selectable) {
            Modifier
        } else {
            Modifier.pointerInput(annotated) {
                detectTapGestures(
                    onTap = { offset ->
                        val pos = layout?.getOffsetForPosition(offset)
                        if (pos != null) {
                            annotated.getStringAnnotations("URL", pos, pos)
                                .firstOrNull()?.let { onLinkClick(it.item) }
                        }
                    },
                    onLongPress = { onLongPress() },
                )
            }
        },
    )
}

private fun buildRichAnnotated(
    body: String,
    highlightQuery: String,
    accent: Color,
    codeBackground: Color,
): AnnotatedString {
    val segments = FeedRichText.parse(body)
    return buildAnnotatedString {
        for (seg in segments) {
            val style = SpanStyle(
                fontWeight = if (seg.bold) FontWeight.Bold else null,
                fontStyle = if (seg.italic) FontStyle.Italic else null,
                fontFamily = if (seg.code) FontFamily.Monospace else null,
                background = if (seg.code) codeBackground else Color.Unspecified,
                color = if (seg.link != null || seg.hashtag) accent else Color.Unspecified,
                textDecoration = when {
                    seg.link != null && !seg.mention -> TextDecoration.Underline
                    seg.strike -> TextDecoration.LineThrough
                    else -> null
                },
            )
            if (seg.link != null) {
                pushStringAnnotation("URL", seg.link)
            }
            withStyle(style) { append(seg.text) }
            if (seg.link != null) pop()
        }
        // Search highlight overlays the rendered text (markers already
        // removed), so it composes with formatting instead of fighting it.
        val query = highlightQuery.trim()
        if (query.isNotEmpty()) {
            val plain = toAnnotatedString().text
            var from = 0
            while (from < plain.length) {
                val idx = plain.indexOf(query, from, ignoreCase = true)
                if (idx < 0) break
                addStyle(
                    SpanStyle(background = accent.copy(alpha = 0.35f)),
                    idx,
                    idx + query.length,
                )
                from = idx + query.length
            }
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
    val feedState by TelegramFeedRepository.state.collectAsStateWithLifecycle()
    var progress by remember(parsed.mediaCrc32) { mutableStateOf<Int?>(null) }
    var error by remember(parsed.mediaCrc32) { mutableStateOf<String?>(null) }
    var savedFile by remember(parsed.mediaCrc32) { mutableStateOf<File?>(null) }
    var autoAttempted by remember(parsed.mediaCrc32) { mutableStateOf(false) }
    val kind = parsed.media ?: return
    val tooLarge = parsed.mediaSizeBytes > 32L * 1024 * 1024

    fun startDownload(saveCopy: Boolean) {
        if (progress != null || tooLarge || savedFile != null) return
        error = null
        progress = 0
        scope.launch {
            try {
                val file = TelegramFeedRepository.downloadMedia(parsed) { done, total ->
                    progress = if (total > 0) done * 100 / total else 0
                }
                savedFile = file
                if (saveCopy &&
                    kind != FeedMediaKind.IMAGE &&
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
    }

    // Auto-download small photos when enabled (default OFF, 1.5.1).
    LaunchedEffect(
        feedState.autoDownloadPhotos, feedState.autoDownloadMaxKb,
        parsed.mediaCrc32,
    ) {
        if (!autoAttempted && feedState.autoDownloadPhotos &&
            kind == FeedMediaKind.IMAGE &&
            parsed.mediaSizeBytes in 1..(
                (if (feedState.dataSaver) {
                    minOf(feedState.autoDownloadMaxKb, 100)
                } else {
                    feedState.autoDownloadMaxKb
                }) * 1024L
            )
        ) {
            autoAttempted = true
            startDownload(saveCopy = false)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier.clickable(enabled = progress == null && !tooLarge) {
                startDownload(saveCopy = true)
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
            (kind == FeedMediaKind.VIDEO || kind == FeedMediaKind.AUDIO)
        ) {
            InlineMediaPlayer(file = file, kind = kind)
        }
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


/**
 * Inline playback for downloaded voice/video posts using platform
 * players only (VideoView / MediaPlayer): no extra media dependency,
 * so APK size stays flat. Play/pause + seek; released on dispose.
 */
@Composable
private fun InlineMediaPlayer(file: File, kind: FeedMediaKind) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    var playing by remember(file.absolutePath) { mutableStateOf(false) }
    var positionMs by remember(file.absolutePath) { mutableIntStateOf(0) }
    var durationMs by remember(file.absolutePath) { mutableIntStateOf(0) }
    var failed by remember(file.absolutePath) { mutableStateOf(false) }

    val videoView = remember(file.absolutePath) {
        if (kind != FeedMediaKind.VIDEO) null else VideoViewHolder()
    }
    val audioPlayer = remember(file.absolutePath) {
        if (kind != FeedMediaKind.AUDIO) null else runCatching {
            MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnPreparedListener { durationMs = it.duration.coerceAtLeast(0) }
                setOnCompletionListener {
                    playing = false
                    positionMs = durationMs
                }
                setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
                prepareAsync()
            }
        }.getOrElse { failed = true; null }
    }
    DisposableEffect(file.absolutePath) {
        onDispose {
            runCatching { videoView?.view?.stopPlayback() }
            runCatching { audioPlayer?.release() }
        }
    }
    LaunchedEffect(file.absolutePath, playing) {
        while (true) {
            positionMs = runCatching {
                when (kind) {
                    FeedMediaKind.VIDEO -> videoView?.view?.currentPosition ?: positionMs
                    else -> audioPlayer?.currentPosition ?: positionMs
                }
            }.getOrDefault(positionMs)
            delay(500)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (kind == FeedMediaKind.VIDEO) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).also { view ->
                        videoView?.view = view
                        view.setVideoPath(file.absolutePath)
                        view.setOnPreparedListener { mp ->
                            durationMs = mp.duration.coerceAtLeast(0)
                        }
                        view.setOnCompletionListener {
                            playing = false
                            positionMs = durationMs
                        }
                        view.setOnErrorListener { _, _, _ ->
                            failed = true
                            playing = false
                            true
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 320.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black),
            )
        }
        if (failed) {
            Text(
                text = s.telegram.mediaFailed,
                fontFamily = VazirmatnFontFamily,
                color = c.statusRed,
                fontSize = 11.sp,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.accent.copy(alpha = if (c.isDark) 0.16f else 0.12f))
                    .clickable(enabled = !failed) {
                        runCatching {
                            if (playing) {
                                when (kind) {
                                    FeedMediaKind.VIDEO -> videoView?.view?.pause()
                                    else -> audioPlayer?.pause()
                                }
                                playing = false
                            } else {
                                if (durationMs > 0 && positionMs >= durationMs) {
                                    when (kind) {
                                        FeedMediaKind.VIDEO -> videoView?.view?.seekTo(0)
                                        else -> audioPlayer?.seekTo(0)
                                    }
                                    positionMs = 0
                                }
                                when (kind) {
                                    FeedMediaKind.VIDEO -> videoView?.view?.start()
                                    else -> audioPlayer?.start()
                                }
                                playing = true
                            }
                        }.onFailure { failed = true; playing = false }
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    text = if (playing) s.telegram.mediaPause else s.telegram.mediaPlay,
                    fontFamily = VazirmatnFontFamily,
                    color = c.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Slider(
                value = if (durationMs > 0) {
                    positionMs.toFloat() / durationMs.toFloat()
                } else {
                    0f
                },
                onValueChange = { fraction ->
                    if (durationMs > 0) {
                        val target = (fraction * durationMs).toInt()
                        positionMs = target
                        runCatching {
                            when (kind) {
                                FeedMediaKind.VIDEO -> videoView?.view?.seekTo(target)
                                else -> audioPlayer?.seekTo(target)
                            }
                        }
                    }
                },
                modifier = Modifier.weight(1f),
            )
            Text(
                text = formatPlaybackTime(positionMs) + " / " +
                    formatPlaybackTime(durationMs),
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.sp,
            )
        }
    }
}

private class VideoViewHolder {
    var view: VideoView? = null
}

private fun formatPlaybackTime(ms: Int): String {
    val totalSec = (ms.coerceAtLeast(0) / 1000)
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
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
// Display settings + media gallery sheets (batch 3)
// ---------------------------------------------------------------------

/**
 * Collapsible Telegram-settings section header (1.5.2): the sheet
 * was one long tangled list; settings now live in clear sections
 * (display / downloads / translation / notifications / widget).
 */
@Composable
private fun TelegramSettingsSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val c = LocalSubColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.surfaceElevated)
            .clickable { onToggle() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            fontFamily = VazirmatnFontFamily,
            color = c.inkPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = if (expanded) "▾" else "▸",
            fontFamily = VazirmatnFontFamily,
            color = c.accent,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramDisplaySheet(
    state: TelegramFeedState,
    onDismiss: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var clearConfirmOpen by remember { mutableStateOf(false) }
    var openSection by rememberSaveable { mutableStateOf("display") }
    val sheetContext = LocalContext.current
    LaunchedEffect(Unit) { TelegramFeedRepository.refreshDownloadedSize() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.sheetSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = s.telegram.displaySettingsTitle,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            TelegramSettingsSection(
                title = s.telegram.settingsSectionDisplay,
                expanded = openSection == "display",
                onToggle = {
                    openSection = if (openSection == "display") "" else "display"
                },
            )
            if (openSection == "display") {
            Text(
                text = s.telegram.fontSizeLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(12f, 13.5f, 15f, 16.5f).forEach { size ->
                    FeedViewChip(
                        label = if (size == size.toInt().toFloat()) {
                            size.toInt().toString()
                        } else {
                            size.toString()
                        },
                        selected = state.postFontSizeSp == size,
                        onClick = { TelegramFeedRepository.setPostFontSize(size) },
                    )
                }
            }
            Text(
                text = s.telegram.bubbleStyleLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedViewChip(
                    label = s.telegram.bubbleCard,
                    selected = state.bubbleStyle == "card",
                    onClick = { TelegramFeedRepository.setBubbleStyle("card") },
                )
                FeedViewChip(
                    label = s.telegram.bubbleFlat,
                    selected = state.bubbleStyle == "flat",
                    onClick = { TelegramFeedRepository.setBubbleStyle("flat") },
                )
                FeedViewChip(
                    label = s.telegram.bubbleAccent,
                    selected = state.bubbleStyle == "accent",
                    onClick = { TelegramFeedRepository.setBubbleStyle("accent") },
                )
            }

            // ---- AMOLED black, Telegram tab only (1.5.2) ----
            Text(
                text = s.telegram.amoledLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = s.telegram.amoledHint,
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.5.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedViewChip(
                    label = s.telegram.translateOff,
                    selected = !state.amoledBlack,
                    onClick = { TelegramFeedRepository.setAmoledBlack(false) },
                )
                FeedViewChip(
                    label = s.telegram.translateOn,
                    selected = state.amoledBlack,
                    onClick = { TelegramFeedRepository.setAmoledBlack(true) },
                )
            }

            }
            TelegramSettingsSection(
                title = s.telegram.settingsSectionDownloads,
                expanded = openSection == "downloads",
                onToggle = {
                    openSection = if (openSection == "downloads") "" else "downloads"
                },
            )
            if (openSection == "downloads") {
            // ---- Auto-download photos (1.5.1, default off) ----
            Text(
                text = s.telegram.autoDownloadLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = s.telegram.autoDownloadHint,
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.5.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedViewChip(
                    label = s.telegram.autoDownloadOff,
                    selected = !state.autoDownloadPhotos,
                    onClick = {
                        TelegramFeedRepository.setAutoDownload(
                            false, state.autoDownloadMaxKb,
                        )
                    },
                )
                FeedViewChip(
                    label = s.telegram.autoDownloadOn,
                    selected = state.autoDownloadPhotos,
                    onClick = {
                        TelegramFeedRepository.setAutoDownload(
                            true, state.autoDownloadMaxKb,
                        )
                    },
                )
            }
            if (state.autoDownloadPhotos) {
                Text(
                    text = s.telegram.autoDownloadCapLabel,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(100, 500, 1024, 2048).forEach { kb ->
                        FeedViewChip(
                            label = if (kb >= 1024) "${kb / 1024} MB" else "$kb KB",
                            selected = state.autoDownloadMaxKb == kb,
                            onClick = {
                                TelegramFeedRepository.setAutoDownload(true, kb)
                            },
                        )
                    }
                }
            }

            // ---- Data saver (1.5.4) ----
            Text(
                text = s.telegram.dataSaverLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = s.telegram.dataSaverHint,
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.5.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedViewChip(
                    label = s.telegram.autoDownloadOff,
                    selected = !state.dataSaver,
                    onClick = { TelegramFeedRepository.setDataSaver(false) },
                )
                FeedViewChip(
                    label = s.telegram.autoDownloadOn,
                    selected = state.dataSaver,
                    onClick = { TelegramFeedRepository.setDataSaver(true) },
                )
            }

            // ---- Clear downloaded content (1.5.2) ----
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            Text(
                text = s.telegram.clearDownloadsLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = s.telegram.clearDownloadsSize(
                    formatBytes(state.downloadedBytes),
                ),
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 12.sp,
            )
            Text(
                text = s.telegram.cacheMediaLabel + ": " +
                    formatBytes(state.downloadedMediaBytes) + " · " +
                    s.telegram.cacheAvatarsLabel + ": " +
                    formatBytes(state.downloadedAvatarBytes) + " · " +
                    s.telegram.cacheFeedLabel + ": " +
                    formatBytes(state.downloadedCacheBytes),
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.5.sp,
            )
            PrimaryPillButton(
                text = s.telegram.clearDownloadsBtn,
                onClick = { clearConfirmOpen = true },
                modifier = Modifier.fillMaxWidth(),
            )
            if (clearConfirmOpen) {
                AlertDialog(
                    onDismissRequest = { clearConfirmOpen = false },
                    title = {
                        Text(
                            s.telegram.clearDownloadsConfirmTitle,
                            fontFamily = VazirmatnFontFamily,
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    text = {
                        Text(
                            s.telegram.clearDownloadsConfirmBody,
                            fontFamily = VazirmatnFontFamily,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            clearConfirmOpen = false
                            TelegramFeedRepository.clearDownloadedContent()
                            Toast.makeText(
                                sheetContext,
                                s.telegram.clearDownloadsDone,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }) {
                            Text(
                                s.telegram.clearDownloadsBtn,
                                fontFamily = VazirmatnFontFamily,
                                color = c.statusRed,
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { clearConfirmOpen = false }) {
                            Text(
                                s.telegram.cancel,
                                fontFamily = VazirmatnFontFamily,
                            )
                        }
                    },
                )
            }

            }
            TelegramSettingsSection(
                title = s.telegram.settingsSectionTranslate,
                expanded = openSection == "translate",
                onToggle = {
                    openSection = if (openSection == "translate") "" else "translate"
                },
            )
            if (openSection == "translate") {
            // ---- Offline translation (1.5.2, opt-in, default off) ----
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            Text(
                text = s.telegram.translateLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = s.telegram.translateHint,
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.5.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedViewChip(
                    label = s.telegram.translateOff,
                    selected = !state.translateEnabled,
                    onClick = { TelegramFeedRepository.setTranslateEnabled(false) },
                )
                FeedViewChip(
                    label = s.telegram.translateOn,
                    selected = state.translateEnabled,
                    onClick = { TelegramFeedRepository.setTranslateEnabled(true) },
                )
            }
            if (state.translateEnabled) {
                Text(
                    text = when (state.translatePackState) {
                        "ready" -> s.telegram.translateReady
                        "error" -> s.telegram.translateFailed
                        else -> s.telegram.translateDownloading
                    },
                    fontFamily = VazirmatnFontFamily,
                    color = if (state.translatePackState == "error") {
                        c.statusRed
                    } else {
                        c.accent
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (state.translatePackState == "error") {
                    PrimaryPillButton(
                        text = s.telegram.retry,
                        onClick = {
                            TelegramFeedRepository.setTranslateEnabled(true)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            TextButton(onClick = {
                TelegramFeedRepository.deleteTranslatePacks()
                Toast.makeText(
                    sheetContext,
                    s.telegram.translatePackDeleted,
                    Toast.LENGTH_SHORT,
                ).show()
            }) {
                Text(
                    s.telegram.translateDeletePack,
                    fontFamily = VazirmatnFontFamily,
                    color = c.statusRed,
                )
            }

            }
            TelegramSettingsSection(
                title = s.telegram.settingsSectionNotifications,
                expanded = openSection == "notifications",
                onToggle = {
                    openSection = if (openSection == "notifications") "" else "notifications"
                },
            )
            if (openSection == "notifications") {
            Text(
                text = s.telegram.notificationsHint,
                fontFamily = VazirmatnFontFamily,
                color = c.inkMuted,
                fontSize = 11.5.sp,
            )
            if (state.notifyChannels.isEmpty()) {
                Text(
                    text = s.telegram.noNotifyChannels,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkMuted,
                    fontSize = 12.sp,
                )
            } else {
                state.channels
                    .filter { it.name in state.notifyChannels }
                    .forEach { channel ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = channel.title,
                                fontFamily = VazirmatnFontFamily,
                                color = c.inkPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            TextButton(onClick = {
                                TelegramFeedRepository.toggleNotifyChannel(channel)
                            }) {
                                Text(
                                    s.telegram.notifyOffChannel,
                                    fontFamily = VazirmatnFontFamily,
                                    color = c.accent,
                                )
                            }
                        }
                    }
            }
            }
            TelegramSettingsSection(
                title = s.telegram.settingsSectionWidget,
                expanded = openSection == "widget",
                onToggle = {
                    openSection = if (openSection == "widget") "" else "widget"
                },
            )
            if (openSection == "widget") {
            // ---- Home-screen widget settings (1.5.1) ----
            val ws = state.widgetSettings
            fun updateWidget(
                next: app.subscanner.android.core.TelegramWidgetSettings,
            ) = TelegramFeedRepository.setWidgetSettings(next)

            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            Text(
                text = s.telegram.widgetSettingsTitle,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = s.telegram.widgetSourceLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedViewChip(
                    label = s.telegram.widgetSourceAll,
                    selected = ws.source == "all",
                    onClick = { updateWidget(ws.copy(source = "all")) },
                )
                FeedViewChip(
                    label = s.telegram.widgetSourcePinned,
                    selected = ws.source == "pinned",
                    onClick = { updateWidget(ws.copy(source = "pinned")) },
                )
                FeedViewChip(
                    label = s.telegram.widgetSourceChannel,
                    selected = ws.source == "channel",
                    onClick = {
                        updateWidget(
                            ws.copy(
                                source = "channel",
                                channelName = ws.channelName.ifBlank {
                                    state.visibleChannels.firstOrNull()?.name
                                        ?: ""
                                },
                            ),
                        )
                    },
                )
            }
            if (ws.source == "channel" || ws.tapTarget == "channel") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.visibleChannels, key = { it.name }) { ch ->
                        FeedViewChip(
                            label = ch.title,
                            selected = ws.channelName == ch.name,
                            onClick = {
                                updateWidget(ws.copy(channelName = ch.name))
                            },
                        )
                    }
                }
            }
            Text(
                text = s.telegram.widgetCountLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(2, 3, 4, 5, 6).forEach { n ->
                    FeedViewChip(
                        label = n.toString(),
                        selected = ws.count == n,
                        onClick = { updateWidget(ws.copy(count = n)) },
                    )
                }
            }
            Text(
                text = s.telegram.widgetThemeLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedViewChip(
                    label = s.telegram.widgetThemeApp,
                    selected = ws.theme == "app",
                    onClick = { updateWidget(ws.copy(theme = "app")) },
                )
                FeedViewChip(
                    label = s.telegram.widgetThemeLight,
                    selected = ws.theme == "light",
                    onClick = { updateWidget(ws.copy(theme = "light")) },
                )
                FeedViewChip(
                    label = s.telegram.widgetThemeDark,
                    selected = ws.theme == "dark",
                    onClick = { updateWidget(ws.copy(theme = "dark")) },
                )
            }
            Text(
                text = s.telegram.widgetOpacityLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(50, 70, 85, 100).forEach { pct ->
                    FeedViewChip(
                        label = "$pct%",
                        selected = ws.opacityPercent == pct,
                        onClick = {
                            updateWidget(ws.copy(opacityPercent = pct))
                        },
                    )
                }
            }
            Text(
                text = s.telegram.widgetRefreshLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    0 to s.telegram.widgetRefreshManual,
                    30 to "30m",
                    60 to "1h",
                    180 to "3h",
                    360 to "6h",
                ).forEach { (mins, label) ->
                    FeedViewChip(
                        label = label,
                        selected = ws.refreshMinutes == mins,
                        onClick = {
                            updateWidget(ws.copy(refreshMinutes = mins))
                        },
                    )
                }
            }
            Text(
                text = s.telegram.widgetTapLabel,
                fontFamily = VazirmatnFontFamily,
                color = c.inkSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedViewChip(
                    label = s.telegram.widgetTapTelegram,
                    selected = ws.tapTarget == "telegram",
                    onClick = { updateWidget(ws.copy(tapTarget = "telegram")) },
                )
                FeedViewChip(
                    label = s.telegram.widgetTapTimeline,
                    selected = ws.tapTarget == "timeline",
                    onClick = { updateWidget(ws.copy(tapTarget = "timeline")) },
                )
                FeedViewChip(
                    label = s.telegram.widgetTapChannel,
                    selected = ws.tapTarget == "channel",
                    onClick = {
                        updateWidget(
                            ws.copy(
                                tapTarget = "channel",
                                channelName = ws.channelName.ifBlank {
                                    state.visibleChannels.firstOrNull()?.name
                                        ?: ""
                                },
                            ),
                        )
                    },
                )
            }
            PrimaryPillButton(
                text = s.telegram.widgetRefreshNow,
                onClick = { TelegramFeedRepository.refreshWidgetNow() },
                modifier = Modifier.fillMaxWidth(),
            )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramGallerySheet(
    channel: FeedChannel,
    onDismiss: () -> Unit,
) {
    val c = LocalSubColors.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val files = remember(channel.name) {
        TelegramFeedRepository.downloadedMediaFiles(channel.name)
    }
    var previewPath by remember { mutableStateOf<String?>(null) }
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
            Text(
                text = s.telegram.galleryTitle,
                fontFamily = VazirmatnFontFamily,
                color = c.inkPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            if (files.isEmpty()) {
                Text(
                    text = s.telegram.galleryEmpty,
                    fontFamily = VazirmatnFontFamily,
                    color = c.inkMuted,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 460.dp),
                ) {
                    gridItems(files, key = { it.absolutePath }) { file ->
                        val bitmap = remember(file.absolutePath) {
                            runCatching {
                                val opts = BitmapFactory.Options().apply {
                                    inSampleSize = 4
                                }
                                BitmapFactory.decodeFile(file.absolutePath, opts)
                            }.getOrNull()
                        }
                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.surfaceElevated)
                                .clickable { previewPath = file.absolutePath },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                PhotoIcon(color = c.inkMuted, size = 22.dp)
                            }
                        }
                    }
                }
            }
        }
    }
    val preview = previewPath
    if (preview != null) {
        AlertDialog(
            onDismissRequest = { previewPath = null },
            confirmButton = {
                TextButton(onClick = { previewPath = null }) {
                    Text(s.telegram.cancel, fontFamily = VazirmatnFontFamily)
                }
            },
            text = {
                val bitmap = remember(preview) {
                    runCatching { BitmapFactory.decodeFile(preview) }.getOrNull()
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
            },
        )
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
