package com.dhevv.island

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings

/** Host CADANGAN (izin overlay). Kalau mode Aksesibilitas aktif, service ini langsung berhenti. */
class IslandService : Service() {

    private var overlay: IslandOverlay? = null

    override fun onCreate() {
        super.onCreate()
        startAsForeground()

        if (Island.a11yActive || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        val o = IslandOverlay(this, a11y = false)
        overlay = o
        Island.overlay = o
        o.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        overlay?.let {
            it.stop()
            if (Island.overlay === it) Island.overlay = null
        }
        overlay = null
        super.onDestroy()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Dynamic Island", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Dynamic Island aktif")
            .setContentText("Ketuk untuk buka pengaturan")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private companion object {
        const val CHANNEL = "island_service"
        const val NOTIF_ID = 1
    }
}
