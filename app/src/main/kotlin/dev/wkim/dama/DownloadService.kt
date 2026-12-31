package dev.wkim.dama

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import dev.wkim.dama.core.Progress
import dev.wkim.dama.core.Video
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 화면을 꺼도 이어지도록 알림을 띄우고 한 번에 하나씩 받는다. */
class DownloadService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val notices by lazy { getSystemService(NotificationManager::class.java) }

    @Volatile private var cancelled = false
    private var running = false
    private var processId = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            if (running) cancel() else stopSelf()
            return START_NOT_STICKY
        }
        notices.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_download), NotificationManager.IMPORTANCE_LOW)
        )
        val job = Session.waiting
        val first = progressNotice(job?.fileName.orEmpty(), getString(R.string.stage_download), null)
        startForeground(PROGRESS_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (running) return START_NOT_STICKY
        Session.waiting = null
        if (job == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        Thread({ run(job) }, "download").start()
        return START_NOT_STICKY
    }

    /** 안드로이드 15부터 이 종류의 작업에는 시간 제한이 있다. */
    override fun onTimeout(startId: Int, fgsType: Int) = cancel()

    private fun cancel() {
        cancelled = true
        val id = processId
        Thread { Session.engine.stop(id) }.start()
    }

    private fun run(job: Job) {
        val wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dama:download")
        wake.acquire(TimeUnit.HOURS.toMillis(3))
        val folder = Session.workFolder(this)
        val result = try {
            val file = try {
                fetch(job, job.video, folder)
            } catch (e: Exception) {
                if (cancelled) throw e
                // 받는 주소는 몇 시간 뒤 만료된다. 정보를 새로 읽어 같은 품질로 한 번 더 시도한다.
                show(job, null, null, R.string.stage_retry)
                processId = "retry-${System.nanoTime()}"
                val again = Session.engine.info(job.video.url, processId)
                if (cancelled) throw e
                fetch(job, again, folder)
            }
            if (cancelled) throw IOException("cancelled")
            show(job, null, null, R.string.stage_save)
            val name = "${job.fileName}.${job.kind.ext}"
            val uri = publish(file, name, job.kind.mime)
            Download.Done(savedName(uri) ?: name, uri, job.kind.mime, file.length())
        } catch (e: Exception) {
            if (cancelled) Download.None else Download.Failed(Session.explain(e))
        } finally {
            folder.deleteRecursively()
            if (wake.isHeld) wake.release()
        }
        main.post {
            running = false
            Session.setDownload(result)
            stopForeground(STOP_FOREGROUND_REMOVE)
            when (result) {
                is Download.Done -> doneNotice(result.fileName, getString(R.string.done_notice))
                is Download.Failed -> doneNotice(job.fileName, getString(result.failure.message))
                else -> Unit
            }
            stopSelf()
        }
    }

    private fun fetch(job: Job, video: Video, folder: File): File {
        val choice = video.choices(job.kind).firstOrNull { it.label == job.choice.label }
            ?: throw IOException("${job.choice.label} is no longer offered")
        val progress = Progress(choice.downloadBytes)
        var shownAt = 0L
        processId = "download-${System.nanoTime()}"
        return Session.engine.download(
            video, job.kind, choice, job.title, job.artist, job.cover, folder, processId,
        ) { line ->
            // 프로세스가 막 시작되는 순간에 누른 취소도 놓치지 않는다.
            if (cancelled) Session.engine.stop(processId)
            val now = System.currentTimeMillis()
            if (progress.read(line) && (progress.converting || now - shownAt > 400)) {
                shownAt = now
                show(
                    job, progress.percent, progress.speed,
                    if (progress.converting) R.string.stage_convert else R.string.stage_download,
                )
            }
        }
    }

    private fun show(job: Job, percent: Int?, speed: Long?, stage: Int) {
        main.post {
            if (cancelled || !running) return@post
            Session.setDownload(Download.Running(job, percent, speed, stage))
            notices.notify(PROGRESS_ID, progressNotice(job.fileName, getString(stage), percent))
        }
    }

    /** 내장 메모리의 Download 폴더로 옮긴다. 이름이 겹치면 시스템이 (1)을 붙인다. */
    private fun publish(file: File, name: String, mime: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("cannot create the file in Download")
        try {
            val out = contentResolver.openOutputStream(uri) ?: throw IOException("cannot write to Download")
            out.use { o -> file.inputStream().use { it.copyTo(o, 1 shl 18) } }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    private fun savedName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun progressNotice(name: String, stage: String, percent: Int?): Notification {
        val stop = PendingIntent.getService(this, 1, cancelIntent(this), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(name)
            .setContentText(if (percent == null) stage else "$stage $percent%")
            .setProgress(100, percent ?: 0, percent == null)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.cancel), stop).build())
            .build()
    }

    private fun doneNotice(name: String, text: String) = notices.notify(
        DONE_ID,
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(name)
            .setContentText(text)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build(),
    )

    companion object {
        private const val CHANNEL = "download"
        private const val PROGRESS_ID = 1
        private const val DONE_ID = 2
        private const val CANCEL = "dev.wkim.dama.CANCEL"

        fun cancelIntent(context: android.content.Context): Intent =
            Intent(context, DownloadService::class.java).setAction(CANCEL)
    }
}
