package dev.wkim.dama

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import dev.wkim.dama.core.Job
import dev.wkim.dama.core.Queue
import java.io.File

/** 저장된 파일. [place]는 화면에 보일 폴더 이름. */
class Saved(val fileName: String, val place: String, val uri: Uri, val mime: String, val bytes: Long)

/** 다운로드 대기열과 진행 상황. 대기열은 어느 스레드에서나, 나머지는 메인 스레드에서만 바꾼다. */
object Downloads {
    val queue = Queue<Failure, Saved>()

    var percent: Int? = null
        private set
    var speed: Long? = null
        private set
    var stage = R.string.stage_download
        private set

    /** 다음 영상까지 쉬는 중이면 남은 초. */
    var resting: Int? = null
        private set

    val listeners = LinkedHashSet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    private fun file(context: Context) = File(context.filesDir, "queue.json")

    /** 막히거나 앱이 꺼져 남은 것을 되살린다. 저절로 시작하지는 않는다. */
    fun start(context: Context) {
        val left = runCatching { Job.load(file(context).readText()) }.getOrDefault(emptyList())
        queue.restore(left, Failure(R.string.queue_left))
    }

    fun add(context: Context, jobs: List<Job>) {
        queue.add(jobs)
        launch(context)
    }

    fun resume(context: Context) {
        queue.resume()
        launch(context)
    }

    fun retryFailed(context: Context) {
        queue.retryFailed()
        launch(context)
    }

    fun discard(context: Context) {
        queue.clear()
        changed(context)
    }

    private fun launch(context: Context) {
        changed(context)
        context.startForegroundService(Intent(context, DownloadService::class.java))
    }

    fun show(stage: Int, percent: Int? = null, speed: Long? = null, resting: Int? = null) {
        this.stage = stage
        this.percent = percent
        this.speed = speed
        this.resting = resting
        listeners.toList().forEach { it() }
    }

    /** 대기열이 바뀐 뒤 부른다. 남은 작업을 파일에 적고 화면에 알린다. */
    @Synchronized
    fun changed(context: Context) {
        val view = queue.view()
        val left = listOfNotNull(view.current) + view.waiting
        runCatching { if (left.isEmpty()) file(context).delete() else file(context).writeText(Job.save(left)) }
        main.post { listeners.toList().forEach { it() } }
    }
}
