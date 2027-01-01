package dev.wkim.dama

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import dev.wkim.dama.core.FileNames
import dev.wkim.dama.core.Job
import dev.wkim.dama.core.Playlist
import dev.wkim.dama.core.Progress
import dev.wkim.dama.core.Video
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 화면을 꺼도 이어지도록 알림을 띄우고 대기열을 한 번에 하나씩 받는다. */
class DownloadService : Service() {
    private enum class Cancel { NONE, ONE, ALL, TIME }

    private val main = Handler(Looper.getMainLooper())
    private val notices by lazy { getSystemService(NotificationManager::class.java) }
    private val lock = Object()

    @Volatile private var cancel = Cancel.NONE
    @Volatile private var processId = ""
    private var running = false
    private var lastStart = 0

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Language.wrap(base))

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        when (intent?.action) {
            CANCEL_ONE -> { stop(Cancel.ONE); return START_NOT_STICKY }
            CANCEL_ALL -> { stop(Cancel.ALL); return START_NOT_STICKY }
        }
        notices.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_download), NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(PROGRESS_ID, progressNotice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (!running) begin()
        return START_NOT_STICKY
    }

    /** 안드로이드 15부터 이 종류의 작업에는 시간 제한이 있다. 남은 것은 보관한다. */
    override fun onTimeout(startId: Int, fgsType: Int) = stop(Cancel.TIME)

    private fun begin() {
        running = true
        notices.cancel(DONE_ID)
        Downloads.show(R.string.stage_download)
        Thread(::work, "download").start()
    }

    private fun stop(how: Cancel) {
        if (!running) {
            stopSelf()
            return
        }
        cancel = how
        val id = processId
        synchronized(lock) { lock.notifyAll() }
        Thread { Session.engine.stop(id) }.start()
    }

    private fun work() {
        val queue = Downloads.queue
        while (true) {
            val job = queue.next() ?: break
            Downloads.changed(this)
            val wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dama:download")
            wake.acquire(TimeUnit.HOURS.toMillis(2))
            try {
                queue.save(download(job))
            } catch (e: Exception) {
                val failure = Session.explain(e)
                if (!cancelled()) if (failure.message in HOPELESS) queue.stop(failure) else queue.fail(failure)
            } finally {
                Session.workFolder(this).deleteRecursively()
            }
            if (!finishCancel()) rest()
            finishCancel()
            if (wake.isHeld) wake.release()
            Downloads.changed(this)
        }
        main.post {
            running = false
            // 끝나는 사이에 새로 들어온 것이 있으면 이어서 받는다.
            if (queue.peek() != null) {
                begin()
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
                summaryNotice()
                stopSelf(lastStart)
            }
        }
    }

    private fun cancelled() = cancel != Cancel.NONE

    /** 취소를 눌렀으면 대기열에 반영한다. */
    private fun finishCancel(): Boolean {
        val how = cancel
        cancel = Cancel.NONE
        when (how) {
            Cancel.NONE -> return false
            Cancel.ONE -> Downloads.queue.cancelCurrent()
            Cancel.ALL -> Downloads.queue.cancelAll()
            Cancel.TIME -> Downloads.queue.stop(Failure(R.string.error_time))
        }
        return true
    }

    /** 영상 정보를 새로 읽어야 하는 것이 남았으면 막히지 않게 쉰다. */
    private fun rest() {
        val next = Downloads.queue.peek() ?: return
        if (next.video != null) return
        Downloads.changed(this)
        val until = System.currentTimeMillis() + Playlist.REST.random() * 1000L
        while (!cancelled()) {
            val left = until - System.currentTimeMillis()
            if (left <= 0) return
            show(R.string.stage_rest, resting = ((left + 999) / 1000).toInt())
            synchronized(lock) { if (!cancelled()) lock.wait(minOf(left, 1000L)) }
        }
    }

    private fun download(job: Job): Saved {
        val folder = Session.workFolder(this)
        show(if (job.video == null) R.string.stage_read else R.string.stage_download)
        val video = job.video ?: read(job)
        val file = try {
            fetch(job, video, folder)
        } catch (e: Exception) {
            if (cancelled() || Session.explain(e).message in HOPELESS - R.string.error_network) throw e
            // 받는 주소는 몇 시간 뒤 만료된다. 정보를 새로 읽어 같은 품질로 한 번 더 시도한다.
            show(R.string.stage_retry)
            fetch(job, read(job), folder)
        }
        check()
        show(R.string.stage_save)
        val name = FileNames.safe(job.title ?: video.title) + "." + job.kind.ext
        val place = Folder(job.tree?.let(Uri::parse))
        val uri = Folders.save(this, place, file, name, job.kind.mime, job.subfolder)
        val label = listOfNotNull(Folders.label(this, place), job.subfolder).joinToString("/")
        return Saved(Folders.nameOf(this, uri) ?: name, label, uri, job.kind.mime, file.length())
    }

    private fun check() {
        if (cancelled()) throw IOException("cancelled")
    }

    private fun read(job: Job): Video {
        check()
        processId = "read-${System.nanoTime()}"
        return Session.engine.info(job.url, processId) { if (cancelled()) Session.engine.stop(processId) }.also { check() }
    }

    private fun fetch(job: Job, video: Video, folder: File): File {
        val choice = job.choose(video) ?: throw IOException("${job.exact ?: job.kind.ext} is not offered")
        val cover = if (job.withCover) job.coverUrl ?: Session.firstCover(video)?.url else null
        val progress = Progress(choice.downloadBytes)
        var shownAt = 0L
        check()
        processId = "download-${System.nanoTime()}"
        show(R.string.stage_download)
        return Session.engine.download(
            video, job.kind, choice, job.title ?: video.title, job.artist ?: video.artist, cover, job.album, folder, processId,
        ) { line ->
            // 프로세스가 막 시작되는 순간에 누른 취소도 놓치지 않는다.
            if (cancelled()) Session.engine.stop(processId)
            val now = System.currentTimeMillis()
            if (progress.read(line) && (progress.converting || now - shownAt > 400)) {
                shownAt = now
                show(
                    if (progress.converting) R.string.stage_convert else R.string.stage_download,
                    progress.percent, progress.speed,
                )
            }
        }
    }

    private fun show(stage: Int, percent: Int? = null, speed: Long? = null, resting: Int? = null) {
        main.post {
            if (!running || cancelled()) return@post
            Downloads.show(stage, percent, speed, resting)
            notices.notify(PROGRESS_ID, progressNotice())
        }
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun progressNotice(): Notification {
        val view = Downloads.queue.view()
        val name = (view.current ?: view.waiting.firstOrNull())?.name.orEmpty()
        val percent = Downloads.percent
        val stage = Downloads.resting?.let { getString(R.string.resting, it) } ?: getString(Downloads.stage)
        val stop = PendingIntent.getService(this, 1, cancelIntent(this, all = true), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice)
            .setContentTitle(if (view.total > 1) "${view.position}/${view.total} · $name" else name)
            .setContentText(if (percent == null) stage else "$stage $percent%")
            .setProgress(100, percent ?: 0, percent == null)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    null, getString(if (view.total > 1) R.string.cancel_all else R.string.cancel), stop,
                ).build()
            )
            .build()
    }

    /** 다 받았거나 멈췄을 때. 모두 취소했으면 띄우지 않는다. */
    private fun summaryNotice() {
        val view = Downloads.queue.view()
        val stopped = view.stopped
        val last = view.last
        val (title, text) = when {
            stopped != null -> getString(R.string.queue_stopped, view.waiting.size) to getString(stopped.message)
            view.total == 1 && last != null -> last.fileName to getString(R.string.done_notice, last.place)
            view.total == 1 -> view.failed[0].first.name to getString(view.failed[0].second.message)
            view.total > 1 -> getString(R.string.app_name) to getString(R.string.queue_done, view.saved, view.failed.size)
            else -> return
        }
        notices.notify(
            DONE_ID,
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notice)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        private const val CHANNEL = "download"
        private const val PROGRESS_ID = 1
        private const val DONE_ID = 2
        private const val CANCEL_ONE = "dev.wkim.dama.CANCEL"
        private const val CANCEL_ALL = "dev.wkim.dama.CANCEL_ALL"

        /** 다음 영상도 똑같이 실패할 문제. 남은 것을 보관하고 멈춘다. */
        private val HOPELESS = setOf(
            R.string.error_bot, R.string.error_limit, R.string.error_network, R.string.error_space,
        )

        fun cancelIntent(context: Context, all: Boolean): Intent =
            Intent(context, DownloadService::class.java).setAction(if (all) CANCEL_ALL else CANCEL_ONE)
    }
}
