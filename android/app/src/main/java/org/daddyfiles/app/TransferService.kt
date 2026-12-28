package org.daddyfiles.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps the phone and its Wi-Fi awake while something moves, and shows it in a notification. */
class TransferService : Service() {
    private val scope = MainScope()
    private var awake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (awake != null) return START_NOT_STICKY
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Transfers", NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (_: Exception) {
            // Android refuses this when the app is not in front. The transfer goes on for as long as the app lives.
            stopSelf()
            return START_NOT_STICKY
        }
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "daddyfiles:transfer").apply { acquire(6 * 3600 * 1000L) }
        // Measured on an S25: without this lock it receives at less than half the speed.
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 34) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(mode, "daddyfiles:transfer").apply { acquire() }
        scope.launch {
            var idle = 0
            // Paused by a person is still running. A few seconds of nothing is the end.
            while (idle < 4) {
                delay(1000)
                idle = if (Model.active.isEmpty() && Direct.on == null) idle + 1 else 0
                getSystemService(NotificationManager::class.java).notify(1, notification())
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val all = Model.active.filter { it.state != "asking" }
        val (total, done, speed) = Triple(all.sumOf { it.total }, all.sumOf { it.done }, all.sumOf { it.speed })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val title = when {
            all.isEmpty() && Direct.on != null -> "Direct link is on"
            all.isEmpty() -> "Finished"
            all.size == 1 -> (if (all[0].sending) "Sending to " else "Receiving from ") + all[0].name
            else -> plural(all.size, "transfer")
        }
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.status).setContentTitle(title).setContentText(if (all.isEmpty()) "" else "${size(done)} of ${size(total)}, ${size(speed)}/s")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setColor(0xFF1B7A43.toInt())
            .apply { if (total > 0) setProgress(1000, (done * 1000.0 / total).toInt(), false) }.build()
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { awake?.release() }
        runCatching { wifi?.release() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "transfers"
        private var asked = 0L

        fun start(context: Context) {
            // Asking again costs nothing when it runs, but not five times a second.
            val now = System.currentTimeMillis()
            if (now - asked < 3000) return
            asked = now
            runCatching { context.startForegroundService(Intent(context, TransferService::class.java)) }
        }
    }
}
