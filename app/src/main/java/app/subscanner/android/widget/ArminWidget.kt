package app.subscanner.android.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.unit.ColorProvider
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.subscanner.android.MainActivity
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.scan.ScanManager
import app.subscanner.android.core.AutoBestPhase
import app.subscanner.android.vpn.AutoBestManager
import app.subscanner.android.vpn.VpnManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ArminNg home-screen widget (Armin, 2026-12-28): Material You exactly like
 * the app — dynamic color, expressive polygon hero (shape per state),
 * signature wavy bar, honest connection state, current config/country +
 * ping, connect/disconnect and one-tap auto best-config. FA/EN + RTL follow
 * the in-app language setting.
 */
class ArminWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        ScanManager.init(context)
        val palette = WidgetArt.palette(context)
        val vpn = VpnManager.state.value
        val auto = AutoBestManager.state.value
        val isFa = isFa(context)
        provideContent {
            // Glance mirrors layout by system locale; FA strings + manual
            // button order below keep RTL reading order correct.
            WidgetContent(context, palette, isFa, vpn.status, vpn.activeNode?.countryCode.orEmpty(),
                vpn.activeNode?.country.orEmpty(), vpn.pingMs, auto.phase)
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        @Volatile
        private var lastKey: String = ""

        /** Refresh all widget instances; cheap no-op when nothing visible changed. */
        fun refresh(context: Context) {
            val vpn = VpnManager.state.value
            val auto = AutoBestManager.state.value
            val key = "${vpn.status}|${vpn.activeNode?.countryCode}|${vpn.pingMs}|${auto.phase}|${isFa(context)}"
            if (key == lastKey) return
            lastKey = key
            val appCtx = context.applicationContext
            scope.launch { runCatching { ArminWidget().updateAll(appCtx) } }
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
    val connected = status == VpnStatus.CONNECTED
    val busy = status == VpnStatus.CONNECTING || status == VpnStatus.RECONNECTING ||
        autoPhase == AutoBestPhase.SCANNING || autoPhase == AutoBestPhase.CONNECTING || autoPhase == AutoBestPhase.WAITING_PERMISSION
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
    val bestLabel = if (isFa) "بهترین کانفیگ" else "Best config"

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(Color(palette.surface)))
            .cornerRadius(28.dp)
            .clickable(actionStartActivity<MainActivity>())
            .padding(16.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(WidgetArt.heroBitmap(palette, status)),
                contentDescription = statusText,
                modifier = GlanceModifier.size(72.dp),
            )
            Spacer(GlanceModifier.width(14.dp))
            Column(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    text = statusText,
                    style = TextStyle(
                        color = ColorProvider(Color(WidgetArt.stateColor(palette, status))),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                Text(
                    text = subText,
                    style = TextStyle(
                        color = ColorProvider(Color(palette.muted)),
                        fontSize = 13.sp,
                    ),
                    maxLines = 1,
                )
                Spacer(GlanceModifier.height(6.dp))
                Image(
                    provider = ImageProvider(WidgetArt.waveBitmap(palette, status, pingMs)),
                    contentDescription = null,
                    modifier = GlanceModifier.fillMaxWidth().height(14.dp),
                )
                Spacer(GlanceModifier.height(10.dp))
                Row(modifier = GlanceModifier.fillMaxWidth()) {
                    WidgetButton(
                        label = toggleLabel,
                        bg = if (connected || busy) palette.surface else palette.accentContainer,
                        fg = if (connected || busy) palette.onSurface else palette.onAccentContainer,
                        modifier = GlanceModifier.defaultWeight()
                            .clickable(actionRunCallback<ToggleVpnAction>()),
                    )
                    Spacer(GlanceModifier.width(8.dp))
                    WidgetButton(
                        label = bestLabel,
                        bg = palette.accentContainer,
                        fg = palette.onAccentContainer,
                        modifier = GlanceModifier.defaultWeight()
                            .clickable(actionRunCallback<AutoBestAction>()),
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetButton(label: String, bg: Int, fg: Int, modifier: GlanceModifier) {
    Box(
        modifier = modifier
            .background(ColorProvider(Color(bg)))
            .cornerRadius(99.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = ColorProvider(Color(fg)),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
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

/** One-tap auto best-config from the widget (scan → fastest → connect). */
class AutoBestAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        ScanManager.init(context)
        when {
            AutoBestManager.state.value.isRunning -> AutoBestManager.cancel(context)
            VpnManager.prepareVpnIntent(context) != null -> openApp(context)
            else -> AutoBestManager.start(context) { openApp(context) }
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
