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
import app.subscanner.android.MainActivity
import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedMessage
import app.subscanner.android.core.FeedRichText
import app.subscanner.android.core.FeedTextParser
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Home-screen headlines widget: latest cached Telegram posts (read
 * straight from the feed cache file, no daemon/network), tap opens
 * the Telegram tab. Text is Vazirmatn bitmap like [ArminWidget].
 */
class TelegramWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(
            DpSize(250.dp, 110.dp),
            DpSize(320.dp, 190.dp),
        ),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val palette = WidgetArt.palette(context)
        val isFa = ArminWidget.isFa(context)
        val headlines = loadHeadlines(context)
        provideContent {
            HeadlinesContent(context, palette, isFa, headlines)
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

        data class Headline(val channelTitle: String, val text: String)

        /** Latest post per channel from the newest feed cache file. */
        fun loadHeadlines(context: Context, limit: Int = 4): List<Headline> =
            runCatching {
                val dir = File(context.filesDir, "telegram_feed")
                val cache = dir.listFiles()
                    .orEmpty()
                    .filter { it.name.startsWith("cache_") && it.name.endsWith(".json") }
                    .maxByOrNull { it.lastModified() }
                    ?: return emptyList()
                val root = JSONObject(cache.readText(Charsets.UTF_8))
                val chArr = root.optJSONArray("channels") ?: return emptyList()
                val channels = (0 until chArr.length())
                    .mapNotNull { chArr.optJSONObject(it) }
                    .map { FeedChannel.fromJson(it) }
                val msgObj = root.optJSONObject("messages") ?: JSONObject()
                channels.mapNotNull { channel ->
                    val arr = msgObj.optJSONArray(channel.name) ?: return@mapNotNull null
                    val latest = (0 until arr.length())
                        .mapNotNull { arr.optJSONObject(it) }
                        .map { FeedMessage.fromJson(it) }
                        .maxByOrNull { it.timestampSec }
                        ?: return@mapNotNull null
                    val body = FeedTextParser.parse(latest.text).body
                    val plain = FeedRichText.plainText(body)
                        .replace('\n', ' ').trim()
                    if (plain.isBlank()) {
                        null
                    } else {
                        latest.timestampSec to Headline(
                            channelTitle = channel.title,
                            text = plain.take(90),
                        )
                    }
                }.sortedByDescending { it.first }
                    .take(limit)
                    .map { it.second }
            }.getOrDefault(emptyList())
    }
}

class TelegramWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TelegramWidget()
}

/** Opens the app straight on the Telegram tab. */
class OpenTelegramAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    )
                    .putExtra(EXTRA_OPEN_TELEGRAM, true),
            )
        }
    }
}

@Composable
private fun HeadlinesContent(
    context: Context,
    palette: WidgetArt.Palette,
    isFa: Boolean,
    headlines: List<TelegramWidget.Companion.Headline>,
) {
    val size = LocalSize.current
    val maxRows = if (size.height >= 170.dp) 4 else 2
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(Color(palette.surface)))
            .cornerRadius(28.dp)
            .clickable(actionRunCallback<OpenTelegramAction>())
            .padding(16.dp),
    ) {
        Column(modifier = GlanceModifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = GlanceModifier
                        .size(8.dp)
                        .cornerRadius(99.dp)
                        .background(ColorProvider(Color(palette.accent))),
                ) {}
                Spacer(GlanceModifier.width(8.dp))
                HeadlineText(
                    context,
                    if (isFa) "تلگرام" else "Telegram",
                    palette.onSurface,
                    15f,
                    bold = true,
                )
            }
            Spacer(GlanceModifier.height(10.dp))
            if (headlines.isEmpty()) {
                HeadlineText(
                    context,
                    if (isFa) {
                        "هنوز پستی ذخیره نشده — تب تلگرام رو باز کن"
                    } else {
                        "No saved posts yet — open the Telegram tab"
                    },
                    palette.muted,
                    12f,
                )
            } else {
                headlines.take(maxRows).forEachIndexed { index, headline ->
                    if (index > 0) Spacer(GlanceModifier.height(9.dp))
                    HeadlineText(
                        context,
                        headline.channelTitle.take(36),
                        palette.accent,
                        11f,
                        bold = true,
                    )
                    Spacer(GlanceModifier.height(1.dp))
                    HeadlineText(
                        context,
                        headline.text.take(64),
                        palette.onSurface,
                        12.5f,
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
) {
    val (bmp, dims) = WidgetArt.textBitmap(context, text, color, sizeSp, bold)
    Image(
        provider = ImageProvider(bmp),
        contentDescription = text,
        modifier = GlanceModifier.size(width = dims.first.dp, height = dims.second.dp),
    )
}
