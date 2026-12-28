package app.subscanner.android.vpn

import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.subscanner.android.MainActivity
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.scan.ScanManager

/**
 * Android Quick Settings tile for 1-tap VPN toggle from the notification shade.
 */
class SubScannerTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        ScanManager.init(this)
        val cur = VpnManager.state.value
        val active = cur.status == VpnStatus.CONNECTED ||
            cur.status == VpnStatus.CONNECTING ||
            cur.status == VpnStatus.RECONNECTING
        if (active) {
            VpnManager.stopVpn(this)
            refreshTile()
            return
        }
        val prep = VpnManager.prepareVpnIntent(this)
        if (prep != null) {
            // User must approve VPN permission once from the app UI
            val launch = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    android.app.PendingIntent.getActivity(
                        this,
                        42,
                        launch,
                        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(launch)
            }
            return
        }
        val freeMode = app.subscanner.android.core.FreeEngineMode.fromEngine(
            app.subscanner.android.scan.ScanManager.state.value.settings.vpnEngine,
        )
        val best = if (freeMode != null) {
            VpnManager.freeEnginePlaceholderNode(freeMode)
        } else {
            VpnManager.pickBestCandidate()
        }
        if (best != null) {
            VpnManager.startVpn(this, best)
        } else {
            val launch = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    android.app.PendingIntent.getActivity(
                        this,
                        43,
                        launch,
                        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(launch)
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val st = VpnManager.state.value
        when (st.status) {
            VpnStatus.CONNECTED -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = st.activeNode?.let { "${it.countryCode} VPN" } ?: "ArminNg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = if (st.pingMs > 0) "${st.pingMs} ms" else "Connected"
                }
            }
            VpnStatus.CONNECTING, VpnStatus.RECONNECTING -> {
                // Not active until the tunnel really carries traffic.
                tile.state = Tile.STATE_INACTIVE
                tile.label = "ArminNg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = if (st.status == VpnStatus.RECONNECTING) "Switching…" else "Connecting…"
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "ArminNg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Off"
                }
            }
        }
        tile.updateTile()
    }
}
