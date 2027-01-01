package app.subscanner.android.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.unit.ColorProvider
import app.subscanner.android.EXTRA_OPEN_TELEGRAM
import app.subscanner.android.EXTRA_TELEGRAM_OPEN
import app.subscanner.android.MainActivity
import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedMessage
import app.subscanner.android.core.FeedRichText
import app.subscanner.android.core.FeedTextParser
import app.subscanner.android.core.FeedWidgetFilter
import app.subscanner.android.core.FeedTextDirection
import app.subscanner.android.core.TelegramWidgetSettings
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Home-screen headlines widget: latest cached Telegram posts (read
 * straight from the feed cache file, no daemon/network in the widget
 * process), tap opens the configured target. Settings live in
 * subscanner_prefs (feed_widget_*, edited in the Telegram display
 * sheet): source channels, headline count, theme, background opacity,
 * tap target; a header refresh button redraws + warms the feed.
 *
 * 1.5.1 fixes: headline bitmaps ellipsized to the widget width (they
 * overflowed/clipped), cache of the SELECTED profile only (was newest
 * cache of any profile), hidden channels excluded, media-only posts
 * shown with their media label instead of vanishing, periodic update
 * enabled in widget info (was 0 = never).
 */
class TelegramWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(
            DpSize(180.dp, 90.dp),
            DpSize(250.dp, 110.dp),
            DpSize(320.dp, 190.dp),
            DpSize(420.dp, 320.dp),
        ),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val settings = loadSettings(context)
        val palette = WidgetArt.palette(
            context,
            themeOverride = settings.theme.takeIf { it != "app" },
        )
        val isFa = ArminWidget.isFa(context)
        val headlines = loadHeadlines(context, settings)
        provideContent {
            HeadlinesContent(context, palette, isFa, headlines, settings)
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Refresh all instances (called after each feed cache save). */
        fun refresh(context: Context) {
            val appCtx = context.applicationContext
            scope.launch {
                runCatching { TelegramWidget().updateAll(appCtx) }
            }
        }

        fun loadSettings(context: Context): TelegramWidgetSettings {
            val prefs = context.getSharedPreferences(
                "subscanner_prefs", Context.MODE_PRIVATE,
            )
            return TelegramWidgetSettings(
                source = prefs.getString("feed_widget_source", "all") ?: "all",
                channelName = prefs.getString("feed_widget_channel", "") ?: "",
                count = prefs.getInt("feed_widget_count", 4),
                theme = prefs.getString("feed_widget_theme", "app") ?: "app",
                opacityPercent = prefs.getInt("feed_widget_opacity", 100),
                refreshMinutes = prefs.getInt("feed_widget_refresh_min", 60),
                tapTarget = prefs.getString("feed_widget_tap", "telegram")
                    ?: "telegram",
            ).sanitized()
        }

        data class Headline(val channelTitle: String, val text: String)

        private fun profileSet(
            prefs: android.content.SharedPreferences,
            key: String,
            profileId: String?,
        ): List<String> {
            if (profileId.isNullOrBlank()) return emptyList()
            val raw = prefs.getString(key, null) ?: return emptyList()
            return runCatching {
                val arr = JSONObject(raw).optJSONArray(profileId) ?: JSONArray()
                (0 until arr.length())
                    .mapNotNull { arr.optString(it).takeIf { n -> n.isNotBlank() } }
                    .distinct()
            }.getOrDefault(emptyList())
        }

        /** Latest post per selected channel from the selected profile cache. */
        fun loadHeadlines(
            context: Context,
            settings: TelegramWidgetSettings = loadSettings(context),
        ): List<Headline> = runCatching {
            val prefs = context.getSharedPreferences(
                "subscanner_prefs", Context.MODE_PRIVATE,
            )
            val profileId = prefs.getString("feed_selected_profile", null)
            val dir = File(context.filesDir, "telegram_feed")
            val cache = if (!profileId.isNullOrBlank()) {
                val hex = MessageDigest.getInstance("SHA-256")
                    .digest(profileId.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }.take(24)
                File(dir, "cache_$hex.json").takeIf { it.isFile }
            } else {
                null
            } ?: dir.listFiles().orEmpty()
                .filter { it.name.startsWith("cache_") && it.name.endsWith(".json") }
                .maxByOrNull { it.lastModified() }
                ?: return emptyList()
            val root = JSONObject(cache.readText(Charsets.UTF_8))
            val chArr = root.optJSONArray("channels") ?: return emptyList()
            val channels = (0 until chArr.length())
                .mapNotNull { chArr.optJSONObject(it) }
                .map { FeedChannel.fromJson(it) }
            val hidden = profileSet(prefs, "feed_hidden_channels", profileId)
                .toSet()
            val pinned = profileSet(prefs, "feed_pinned_channels", profileId)
            val selected = FeedWidgetFilter.channels(
                channels, hidden, pinned, settings,
            )
            val msgObj = root.optJSONObject("messages") ?: JSONObject()
            val isFa = ArminWidget.isFa(context)
            selected.mapNotNull { channel ->
                val arr = msgObj.optJSONArray(channel.name)
                    ?: return@mapNotNull null
                val latest = (0 until arr.length())
                    .mapNotNull { arr.optJSONObject(it) }
                    .map { FeedMessage.fromJson(it) }
                    .maxByOrNull { it.timestampSec }
                    ?: return@mapNotNull null
                val parsed = FeedTextParser.parse(latest.text)
                val plain = FeedRichText.plainText(parsed.body)
                    .replace('\n', ' ').trim()
                val text = plain.ifBlank {
                    when (parsed.media?.name) {
                        "IMAGE", "STICKER", "GIF" ->
                            if (isFa) "عکس" else "Photo"
                        "VIDEO" -> if (isFa) "ویدیو" else "Video"
                        "FILE" -> parsed.mediaFilename.ifBlank {
                            if (isFa) "فایل" else "File"
                        }
                        "AUDIO" -> if (isFa) "صدا" else "Audio"
                        else -> ""
                    }
                }
                if (text.isBlank()) {
                    null
                } else {
                    latest.timestampSec to Headline(
                        channelTitle = channel.title,
                        text = text.take(140),
                    )
                }
            }.sortedByDescending { it.first }
                .take(settings.count)
                .map { it.second }
        }.getOrDefault(emptyList())
    }
}

class TelegramWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TelegramWidget()
}

/** Opens the app on the configured Telegram target. */
class OpenTelegramAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        runCatching {
            val settings = TelegramWidget.loadSettings(context)
            val open = when (settings.tapTarget) {
                "timeline" -> "timeline"
                "channel" -> settings.channelName
                    .takeIf { it.isNotBlank() }
                    ?.let { "channel:$it" }
                else -> null
            }
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    )
                    .putExtra(EXTRA_OPEN_TELEGRAM, true)
                    .putExtra(EXTRA_TELEGRAM_OPEN, open),
            )
        }
    }
}

/** Header refresh: redraw now + warm the feed for fresher cache. */
class RefreshTelegramWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        runCatching {
            app.subscanner.android.core.TelegramFeedRepository
                .warmUp(context.applicationContext)
        }
        runCatching { TelegramWidget().updateAll(context) }
    }
}

@Composable
private fun HeadlinesContent(
    context: Context,
    palette: WidgetArt.Palette,
    isFa: Boolean,
    headlines: List<TelegramWidget.Companion.Headline>,
    settings: TelegramWidgetSettings,
) {
    val size = LocalSize.current
    val sizeCap = when {
        size.height >= 260.dp -> 6
        size.height >= 170.dp -> 4
        size.height >= 120.dp -> 3
        else -> 2
    }
    val maxRows = minOf(settings.count, sizeCap)
    val textMaxWidth = (size.width.value - 32f).coerceAtLeast(80f)
    val bg = Color(palette.surface)
        .copy(alpha = settings.opacityPercent / 100f)
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(bg))
            .cornerRadius(28.dp)
            .clickable(actionRunCallback<OpenTelegramAction>())
            .padding(16.dp),
    ) {
        Column(modifier = GlanceModifier.fillMaxSize()) {
            // Header follows the app language direction (1.5.2): FA is
            // RTL (title right, refresh left), EN is LTR. Glance rows
            // have no layout-direction, so order is explicit.
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isFa) {
                    RefreshButton(context, palette)
                    Spacer(GlanceModifier.defaultWeight())
                    HeadlineText(
                        context, "تلگرام", palette.onSurface, 15f,
                        bold = true, maxWidthDp = textMaxWidth - 44f,
                    )
                    Spacer(GlanceModifier.width(8.dp))
                    AccentDot(palette)
                } else {
                    AccentDot(palette)
                    Spacer(GlanceModifier.width(8.dp))
                    HeadlineText(
                        context, "Telegram", palette.onSurface, 15f,
                        bold = true, maxWidthDp = textMaxWidth - 44f,
                    )
                    Spacer(GlanceModifier.defaultWeight())
                    RefreshButton(context, palette)
                }
            }
            Spacer(GlanceModifier.height(10.dp))
            if (headlines.isEmpty()) {
                AlignedHeadlineText(
                    context,
                    if (isFa) {
                        "هنوز پستی ذخیره نشده — تب تلگرام رو باز کن"
                    } else {
                        "No saved posts yet — open the Telegram tab"
                    },
                    palette.muted,
                    12f,
                    maxWidthDp = textMaxWidth,
                    rtl = isFa,
                )
            } else {
                headlines.take(maxRows).forEachIndexed { index, headline ->
                    if (index > 0) Spacer(GlanceModifier.height(9.dp))
                    // Each line aligns by its own script (1.5.2): FA
                    // headlines right-aligned RTL, EN left-aligned LTR,
                    // even when channel title and post differ.
                    AlignedHeadlineText(
                        context,
                        headline.channelTitle,
                        palette.accent,
                        11f,
                        bold = true,
                        maxWidthDp = textMaxWidth,
                        rtl = FeedTextDirection.isRtl(headline.channelTitle),
                    )
                    Spacer(GlanceModifier.height(1.dp))
                    AlignedHeadlineText(
                        context,
                        headline.text,
                        palette.onSurface,
                        12.5f,
                        maxWidthDp = textMaxWidth,
                        rtl = FeedTextDirection.isRtl(headline.text),
                    )
                }
            }
        }
    }
}

@Composable
private fun HeadlineText(
    context: Context,
    text: String,
    color: Int,
    sizeSp: Float,
    bold: Boolean = false,
    maxWidthDp: Float = 280f,
) {
    val (bmp, dims) = WidgetArt.textBitmapFit(
        context, text, color, sizeSp, bold, maxWidthDp,
    )
    Image(
        provider = ImageProvider(bmp),
        contentDescription = text,
        modifier = GlanceModifier.size(width = dims.first.dp, height = dims.second.dp),
    )
}

@Composable
private fun AccentDot(palette: WidgetArt.Palette) {
    Box(
        modifier = GlanceModifier
            .size(8.dp)
            .cornerRadius(99.dp)
            .background(ColorProvider(Color(palette.accent))),
    ) {}
}

@Composable
private fun RefreshButton(context: Context, palette: WidgetArt.Palette) {
    Box(
        modifier = GlanceModifier
            .size(30.dp)
            .cornerRadius(99.dp)
            .background(
                ColorProvider(Color(palette.accent).copy(alpha = 0.16f)),
            )
            .clickable(actionRunCallback<RefreshTelegramWidgetAction>()),
        contentAlignment = Alignment.Center,
    ) {
        HeadlineText(
            context, "↻", palette.accent, 15f,
            bold = true, maxWidthDp = 26f,
        )
    }
}

/** Headline text pinned to the right for RTL, left for LTR (1.5.2). */
@Composable
private fun AlignedHeadlineText(
    context: Context,
    text: String,
    color: Int,
    sizeSp: Float,
    bold: Boolean = false,
    maxWidthDp: Float = 280f,
    rtl: Boolean,
) {
    Box(
        modifier = GlanceModifier.fillMaxWidth(),
        contentAlignment = if (rtl) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        HeadlineText(context, text, color, sizeSp, bold, maxWidthDp)
    }
}
