package app.subscanner.android.vpn

import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.subscanner.android.MainActivity
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.VpnEngine
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.firefox.FirefoxCoreManager
import app.subscanner.android.scan.ScanManager

/**
 * Android Quick Settings tile for 1-tap VPN toggle (supports both Xray and Firefox engines).
 */
class SubScannerTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        ScanManager.init(this)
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
            openAppFromTile(42)
            return
        }

        val engine = ScanManager.state.value.settings.vpnEngine
        if (engine == VpnEngine.FIREFOX) {
            if (FirefoxCoreManager.state.value.hasAccount) {
                VpnManager.startFirefoxVpn(this)
            } else {
                openAppFromTile(44)
                return
            }
        } else {
            val best = VpnManager.pickBestCandidate()
            if (best != null) {
                VpnManager.startVpn(this, best)
            } else {
                openAppFromTile(43)
                return
            }
        }
        refreshTile()
    }

    private fun openAppFromTile(requestCode: Int) {
        val launch = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                android.app.PendingIntent.getActivity(
                    this,
                    requestCode,
                    launch,
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(launch)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val st = VpnManager.state.value
        val isFa = ScanManager.state.value.settings.language == AppLanguage.FA
        when (st.status) {
            VpnStatus.CONNECTED -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = st.activeNode?.let { "${it.countryCode} VPN" } ?: "ArminNg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = if (st.pingMs > 0) "${st.pingMs} ms" else if (isFa) "متصل" else "Connected"
                }
            }
            VpnStatus.CONNECTING, VpnStatus.RECONNECTING -> {
                // Not active until the tunnel really carries traffic.
                tile.state = Tile.STATE_INACTIVE
                tile.label = "ArminNg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = if (st.status == VpnStatus.RECONNECTING) {
                        if (isFa) "جابه‌جایی…" else "Switching…"
                    } else {
                        if (isFa) "در حال اتصال…" else "Connecting…"
                    }
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "ArminNg"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = if (isFa) "خاموش" else "Off"
                }
            }
        }
        tile.updateTile()
    }
}