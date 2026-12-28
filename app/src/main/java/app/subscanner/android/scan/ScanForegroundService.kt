package app.subscanner.android.scan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.subscanner.android.MainActivity
import app.subscanner.android.R
import app.subscanner.android.core.AppLanguage
import app.subscanner.android.core.LogLevel

class ScanForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ScanManager.stopScan()
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel(this)
        val isFa = ScanManager.state.value.settings.language == AppLanguage.FA
        val initialText = if (isFa) "آماده‌سازی اسکنر…" else "Preparing scanner…"
        val notification = buildNotification(this, initialText, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ enforces a 6-hour quota on dataSync foreground services; stop cleanly to avoid RemoteServiceException.
        ScanManager.logExternal("Background scan time limit reached by Android; pausing scanner.", LogLevel.WARN)
        ScanManager.stopScan()
        stopSelf()
    }

    companion object {
        const val CHANNEL_ID = "sub_scanner_progress"
        const val NOTIF_ID = 4102
        const val ACTION_STOP = "app.subscanner.android.STOP_SCAN"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val ch = NotificationChannel(
                        CHANNEL_ID,
                        "Active Scan",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "Shows progress while verifying proxy configs"
                        setShowBadge(false)
                    }
                    nm.createNotificationChannel(ch)
                }
            }
        }

        @Volatile
        private var activeGeneration = -1

        fun start(context: Context, generation: Int = -1) {
            activeGeneration = generation
            val intent = Intent(context, ScanForegroundService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context, generation: Int = -1) {
            if (generation >= 0 && generation != activeGeneration) return
            runCatching { context.stopService(Intent(context, ScanForegroundService::class.java)) }
        }

        fun updateNotification(
            context: Context,
            text: String,
            progressPct: Int,
            generation: Int = -1,
        ) {
            if (generation >= 0 && generation != activeGeneration) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            runCatching { nm.notify(NOTIF_ID, buildNotification(context, text, progressPct)) }
        }

        private fun buildNotification(context: Context, text: String, progressPct: Int): Notification {
            val isFa = ScanManager.state.value.settings.language == AppLanguage.FA
            val stopLabel = if (isFa) "توقف" else "Stop"

            val openIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val stopIntent = PendingIntent.getService(
                context,
                1,
                Intent(context, ScanForegroundService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_scan)
                .setContentTitle("ArminNg")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, progressPct.coerceIn(0, 100), progressPct == 0)
                .setContentIntent(openIntent)
                .addAction(0, stopLabel, stopIntent)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .build()
        }
    }
}