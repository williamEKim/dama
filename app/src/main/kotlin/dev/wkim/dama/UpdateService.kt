package dev.wkim.dama

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import java.util.concurrent.TimeUnit

/** 화면을 떠나도 새 버전을 끝까지 받는다. */
class UpdateService : Service() {
    private val notices by lazy { getSystemService(NotificationManager::class.java) }

    @Volatile private var cancelled = false
    private var running = false

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Language.wrap(base))

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            cancelled = true
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        notices.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.app_update), NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(ID, notice(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (running) return START_NOT_STICKY
        val release = Updates.release
        if (release == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        Thread({
            val wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dama:update")
            wake.acquire(TimeUnit.HOURS.toMillis(2))
            try {
                val saved = Updates.download(this, release, { !cancelled }) { notices.notify(ID, notice(it)) }
                if (saved) notices.notify(DONE_ID, doneNotice(Updates.fileName(release)))
            } finally {
                if (wake.isHeld) wake.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }, "update").start()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
    }

    private fun notice(percent: Int): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notice)
        .setContentTitle(getString(R.string.app_update))
        .setContentText(getString(R.string.update_progress, percent))
        .setProgress(100, percent, false)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 3, Intent(this, SettingsActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        )
        .build()

    private fun doneNotice(name: String): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notice)
        .setContentTitle(getString(R.string.app_update))
        .setContentText(getString(R.string.update_ready, name))
        .setAutoCancel(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 4, Intent(DownloadManager.ACTION_VIEW_DOWNLOADS),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        )
        .build()

    companion object {
        private const val CHANNEL = "update"
        private const val ID = 3
        private const val DONE_ID = 4
        private const val CANCEL = "dev.wkim.dama.CANCEL_UPDATE"

        fun cancelIntent(context: Context): Intent = Intent(context, UpdateService::class.java).setAction(CANCEL)
    }
}
