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
import androidx.glance.action.actionStartActivity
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
import app.subscanner.android.MainActivity
import app.subscanner.android.core.AutoBestPhase
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.scan.ScanManager
import app.subscanner.android.vpn.AutoBestManager
import app.subscanner.android.vpn.VpnManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ArminNg home-screen widget: Material You exactly like the app — dynamic
 * color, expressive polygon hero (shape per state), signature wavy bar,
 * honest connection state (connecting / protected / disconnected), current
 * config/country + ping, connect/disconnect.
 * FA/EN follow the in-app language; all text is bitmap-rendered in
 * Vazirmatn (Glance Text used the system font and broke Persian).
 * Responsive: small (2x1), medium (4x2) and large (4x3) layouts.
 */
class ArminWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(
            DpSize(110.dp, 48.dp),   // small  ~2x1
            DpSize(250.dp, 110.dp),  // medium ~4x2
            DpSize(320.dp, 190.dp),  // large  ~4x3
        ),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        ScanManager.init(context)
        val palette = WidgetArt.palette(context)
        val vpn = VpnManager.state.value
        val auto = AutoBestManager.state.value
        val isFa = isFa(context)
        provideContent {
            WidgetContent(
                context, palette, isFa, vpn.status,
                vpn.activeNode?.countryCode.orEmpty(),
                vpn.activeNode?.country.orEmpty(),
                vpn.pingMs, auto.phase,
            )
        }
    }

    companion object {
        // Off the main thread: provideGlance renders bitmaps for three
        // responsive sizes, and doing that on Main queued up behind UI work.
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        private val lock = Any()
        private var lastKey: String = ""
        private var updating = false
        private var pending = false

        /**
         * Refresh all widget instances, latest-wins coalesced.
         *
         * 1.2.1 bug (Armin): every transition launched its own updateAll,
         * and each render (3 responsive sizes × bitmap art) took long
         * enough that renders queued serially — the widget showed stale
         * intermediate states seconds after the app had moved on. Now at
         * most one render is in flight; transitions during a render only
         * set [pending], and the loop re-renders once with the freshest
         * state (provideGlance re-reads VpnManager.state at render time),
         * so lag is bounded by a single render, never a queue.
         */
        fun refresh(context: Context) {
            val vpn = VpnManager.state.value
            val auto = AutoBestManager.state.value
            // Dedup key must cover everything the render depends on —
            // including language/theme/accent settings, so a settings
            // change refreshes the widget even when VPN state is unchanged.
            val prefs = context.getSharedPreferences("subscanner_prefs", Context.MODE_PRIVATE)
            val key = "${vpn.status}|${vpn.activeNode?.countryCode}|${vpn.activeNode?.country}" +
                "|${vpn.pingMs}|${auto.phase}|${isFa(context)}" +
                "|${prefs.getString("language", "FA")}" +
                "|${prefs.getString("theme_mode", "DARK")}" +
                "|${prefs.getString("accent_preset", "MATERIAL_YOU")}"
            val appCtx = context.applicationContext
            synchronized(lock) {
                if (key == lastKey && !pending) return
                lastKey = key
                if (updating) {
                    pending = true
                    return
                }
                updating = true
            }
            scope.launch {
                while (true) {
                    val result = runCatching { ArminWidget().updateAll(appCtx) }
                    synchronized(lock) {
                        if (result.isFailure) lastKey = "" // allow retry
                        if (!pending) {
                            updating = false
                            return@launch
                        }
                        pending = false
                    }
                }
            }
        }

        fun isFa(context: Context): Boolean {
            val prefs = context.getSharedPreferences("subscanner_prefs", Context.MODE_PRIVATE)
            return (prefs.getString("language", "FA") ?: "FA") == "FA"
        }
    }
}

class ArminWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ArminWidget()
}

@Composable
private fun WidgetContent(
    context: Context,
    palette: WidgetArt.Palette,
    isFa: Boolean,
    status: VpnStatus,
    countryCode: String,
    country: String,
    pingMs: Int,
    autoPhase: AutoBestPhase,
) {
    val size = LocalSize.current
    val connected = status == VpnStatus.CONNECTED
    val busy = status == VpnStatus.CONNECTING || status == VpnStatus.RECONNECTING ||
        autoPhase == AutoBestPhase.SCANNING || autoPhase == AutoBestPhase.CONNECTING ||
        autoPhase == AutoBestPhase.WAITING_PERMISSION
    val statusText = when {
        autoPhase == AutoBestPhase.SCANNING -> if (isFa) "در حال اسکن…" else "Scanning…"
        status == VpnStatus.CONNECTED -> if (isFa) "محافظت‌شده" else "Protected"
        status == VpnStatus.CONNECTING -> if (isFa) "در حال اتصال…" else "Connecting…"
        status == VpnStatus.RECONNECTING -> if (isFa) "در حال اتصال مجدد…" else "Reconnecting…"
        status == VpnStatus.ERROR -> if (isFa) "خطا" else "Error"
        else -> if (isFa) "قطع" else "Disconnected"
    }
    val subText = when {
        countryCode.isNotBlank() && pingMs > 0 -> "$countryCode · ${pingMs}ms"
        country.isNotBlank() -> country
        countryCode.isNotBlank() -> countryCode
        else -> "ArminNg"
    }
    val toggleLabel = when {
        connected || busy -> if (isFa) "قطع" else "Disconnect"
        else -> if (isFa) "اتصال" else "Connect"
    }
    val stateColor = WidgetArt.stateColor(palette, status)

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(Color(palette.surface)))
            .cornerRadius(28.dp)
            .clickable(actionStartActivity<MainActivity>())
            .padding(if (size.height < 90.dp) 10.dp else 16.dp),
    ) {
        when {
            // Small ~2x1: polygon + status + one toggle button.
            size.width < 200.dp || size.height < 90.dp -> Row(
                modifier = GlanceModifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(WidgetArt.heroBitmap(palette, status)),
                    contentDescription = statusText,
                    modifier = GlanceModifier.size(44.dp),
                )
                Spacer(GlanceModifier.width(10.dp))
                Column(modifier = GlanceModifier.defaultWeight()) {
                    BitmapText(context, statusText, stateColor, 15f, bold = true)
                    BitmapText(context, subText, palette.muted, 11.5f)
                }
                Spacer(GlanceModifier.width(8.dp))
                WidgetButton(
                    context = context,
                    label = toggleLabel,
                    bg = if (connected || busy) palette.accentContainer else palette.accent,
                    fg = if (connected || busy) palette.onAccentContainer else palette.surface,
                    modifier = GlanceModifier.clickable(actionRunCallback<ToggleVpnAction>()),
                )
            }

            // Large ~4x3: big hero, status block, wave, tall buttons.
            size.height >= 170.dp -> Column(modifier = GlanceModifier.fillMaxSize()) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        provider = ImageProvider(WidgetArt.heroBitmap(palette, status, sizePx = 288)),
                        contentDescription = statusText,
                        modifier = GlanceModifier.size(88.dp),
                    )
                    Spacer(GlanceModifier.width(16.dp))
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        BitmapText(context, statusText, stateColor, 22f, bold = true)
                        Spacer(GlanceModifier.height(2.dp))
                        BitmapText(context, subText, palette.muted, 14f)
                        if (connected && pingMs > 0) {
                            Spacer(GlanceModifier.height(6.dp))
                            Box(
                                modifier = GlanceModifier
                                    .background(ColorProvider(Color(palette.accentContainer)))
                                    .cornerRadius(99.dp)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                BitmapText(
                                    context,
                                    if (isFa) "پینگ ${pingMs}ms" else "Ping ${pingMs}ms",
                                    palette.onAccentContainer, 12f, bold = true,
                                )
                            }
                        }
                    }
                }
                Spacer(GlanceModifier.height(12.dp))
                Image(
                    provider = ImageProvider(WidgetArt.waveBitmap(palette, status, pingMs, widthPx = 720)),
                    contentDescription = null,
                    modifier = GlanceModifier.fillMaxWidth().height(16.dp),
                )
                Spacer(GlanceModifier.height(14.dp))
                Row(modifier = GlanceModifier.fillMaxWidth()) {
                    WidgetButton(
                        context = context,
                        label = toggleLabel,
                        bg = if (connected || busy) palette.accentContainer else palette.accent,
                        fg = if (connected || busy) palette.onAccentContainer else palette.surface,
                        modifier = GlanceModifier.defaultWeight()
                            .clickable(actionRunCallback<ToggleVpnAction>()),
                        verticalPadding = 12,
                    )
                }
            }

            // Medium ~4x2: hero + status/sub + wave + two buttons.
            else -> Row(
                modifier = GlanceModifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(WidgetArt.heroBitmap(palette, status)),
                    contentDescription = statusText,
                    modifier = GlanceModifier.size(68.dp),
                )
                Spacer(GlanceModifier.width(14.dp))
                Column(modifier = GlanceModifier.defaultWeight()) {
                    BitmapText(context, statusText, stateColor, 17f, bold = true)
                    BitmapText(context, subText, palette.muted, 12.5f)
                    Spacer(GlanceModifier.height(6.dp))
                    Image(
                        provider = ImageProvider(WidgetArt.waveBitmap(palette, status, pingMs)),
                        contentDescription = null,
                        modifier = GlanceModifier.fillMaxWidth().height(13.dp),
                    )
                    Spacer(GlanceModifier.height(10.dp))
                    Row(modifier = GlanceModifier.fillMaxWidth()) {
                        WidgetButton(
                            context = context,
                            label = toggleLabel,
                            bg = if (connected || busy) palette.accentContainer else palette.accent,
                            fg = if (connected || busy) palette.onAccentContainer else palette.surface,
                            modifier = GlanceModifier.defaultWeight()
                                .clickable(actionRunCallback<ToggleVpnAction>()),
                        )
                    }
                }
            }
        }
    }
}

/** Vazirmatn bitmap text (correct Persian shaping, unlike Glance Text). */
@Composable
private fun BitmapText(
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

@Composable
private fun WidgetButton(
    context: Context,
    label: String,
    bg: Int,
    fg: Int,
    modifier: GlanceModifier,
    verticalPadding: Int = 8,
) {
    Box(
        modifier = modifier
            .background(ColorProvider(Color(bg)))
            .cornerRadius(99.dp)
            .padding(horizontal = 12.dp, vertical = verticalPadding.dp),
        contentAlignment = Alignment.Center,
    ) {
        BitmapText(context, label, fg, 13f, bold = true)
    }
}

/** Connect best-known / disconnect; opens the app when VPN permission is missing. */
class ToggleVpnAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        ScanManager.init(context)
        val st = VpnManager.state.value
        val active = st.status == VpnStatus.CONNECTED ||
            st.status == VpnStatus.CONNECTING || st.status == VpnStatus.RECONNECTING
        when {
            active -> VpnManager.stopVpn(context)
            AutoBestManager.state.value.isRunning -> AutoBestManager.cancel(context)
            VpnManager.prepareVpnIntent(context) != null -> openApp(context)
            else -> {
                val best = VpnManager.pickBestCandidate()
                if (best != null) VpnManager.startVpn(context, best) else AutoBestManager.start(context) { openApp(context) }
            }
        }
        ArminWidget.refresh(context)
    }
}

private fun openApp(context: Context) {
    runCatching {
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
