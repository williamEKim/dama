package dev.wkim.dama

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import dev.wkim.dama.core.Choice
import dev.wkim.dama.core.Kind
import dev.wkim.dama.core.Problem
import dev.wkim.dama.core.Video
import dev.wkim.dama.core.VideoException
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class Cover(val url: String, val bitmap: Bitmap, val width: Int, val height: Int, val bytes: Long)

/** 실패 안내. [detail]은 yt-dlp가 남긴 원문. */
class Failure(val message: Int, val detail: String? = null)

class Job(
    val video: Video, val kind: Kind, val choice: Choice,
    val fileName: String, val title: String, val artist: String, val cover: String?,
    val folder: Folder,
)

sealed interface Download {
    data object None : Download
    class Running(val job: Job, val percent: Int?, val speed: Long?, val stage: Int) : Download
    class Done(val fileName: String, val folder: String, val uri: Uri, val mime: String, val bytes: Long) : Download
    class Failed(val failure: Failure) : Download
}

/** 화면이 다시 만들어져도 남는 상태. 값은 메인 스레드에서만 바꾼다. */
object Session {
    lateinit var engine: Engine
        private set

    /** 불러오는 중이면 안내 문구. */
    var busy: Int? = null
        private set
    var failure: Failure? = null
        private set
    var video: Video? = null
        private set
    var cover: Cover? = null
        private set
    var download: Download = Download.None
        private set

    var kind = Kind.MP3
    var withCover = true

    /** 이번 영상에만 쓸 저장 위치. null이면 설정의 기본 위치를 따른다. */
    var folder: Folder? = null
        private set
    private val picked = HashMap<Kind, Choice>()

    /** 서비스가 가져갈 작업. */
    var waiting: Job? = null

    /** 앱 화면과 공유 팝업이 함께 떠 있을 수 있다. */
    val listeners = LinkedHashSet<() -> Unit>()

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newCachedThreadPool()
    private var turn = 0

    fun start(context: Context) {
        engine = Engine(context.applicationContext)
        workFolder(context).deleteRecursively()
    }

    fun workFolder(context: Context) = File(context.cacheDir, "download")

    fun choice(): Choice? {
        val list = video?.choices(kind).orEmpty()
        return picked[kind]?.takeIf { it in list } ?: default(list)
    }

    fun pick(choice: Choice) {
        picked[kind] = choice
        changed()
    }

    fun pick(kind: Kind) {
        this.kind = kind
        changed()
    }

    fun pick(folder: Folder) {
        this.folder = folder
        changed()
    }

    private fun default(list: List<Choice>): Choice? = when (kind) {
        Kind.MP3 -> list.firstOrNull { it.kbps == 192 }
        Kind.MP4 -> list.firstOrNull { it.label.substringBefore('p').toInt() <= 1080 }
    } ?: list.firstOrNull()

    fun load(url: String) {
        val old = turn
        val mine = ++turn
        busy = R.string.busy_loading
        failure = null
        video = null
        cover = null
        folder = null
        picked.clear()
        changed()
        worker.execute {
            engine.stop("info-$old")
            try {
                if (engine.stale) {
                    post(mine) { busy = R.string.busy_engine }
                    // 갱신에 실패해도 들어 있는 버전으로 계속한다.
                    runCatching { engine.update() }
                    post(mine) { busy = R.string.busy_loading }
                }
                val found = engine.info(url, "info-$mine")
                post(mine) {
                    video = found
                    if (found.choices(kind).isEmpty()) kind = if (kind == Kind.MP3) Kind.MP4 else Kind.MP3
                    busy = null
                }
                val image = found.covers.take(8).firstNotNullOfOrNull { fetchCover(it) }
                post(mine) { cover = image }
            } catch (e: Exception) {
                post(mine) {
                    busy = null
                    failure = explain(e)
                }
            }
        }
    }

    fun updateEngine(done: (Failure?) -> Unit) {
        worker.execute {
            val result = runCatching { engine.update() }.exceptionOrNull()
            main.post {
                done(result?.let { Failure(R.string.error_update, it.cause?.message ?: it.message) })
                changed()
            }
        }
    }

    fun begin(context: Context, job: Job) {
        waiting = job
        setDownload(Download.Running(job, null, null, R.string.stage_download))
        context.startForegroundService(Intent(context, DownloadService::class.java))
    }

    fun setDownload(value: Download) {
        download = value
        changed()
    }

    fun explain(e: Throwable): Failure {
        if (e is VideoException) {
            return Failure(
                when (e.problem) {
                    Problem.PLAYLIST -> R.string.error_playlist
                    Problem.LIVE -> R.string.error_live
                    Problem.NO_FORMATS -> R.string.error_formats
                }
            )
        }
        val raw = e.message.orEmpty()
        val line = raw.lines().lastOrNull { it.startsWith("ERROR:") } ?: raw.trim().lines().last()
        fun has(vararg words: String) = words.any { line.contains(it, ignoreCase = true) }
        val message = when {
            has("not a bot") -> R.string.error_bot
            has("confirm your age", "age-restricted") -> R.string.error_age
            has("private video") -> R.string.error_private
            has("video unavailable", "not available", "has been removed") -> R.string.error_unavailable
            has("resolve", "timed out", "network is unreachable", "connection") -> R.string.error_network
            has("no space left", "ENOSPC") -> R.string.error_space
            else -> R.string.error_other
        }
        return Failure(message, line.removePrefix("ERROR:").trim().take(400).ifEmpty { null })
    }

    private fun changed() {
        listeners.toList().forEach { it() }
    }

    /** 그 사이 다른 주소를 불러왔으면 버린다. */
    private fun post(owner: Int, block: () -> Unit) {
        main.post {
            if (owner == turn) {
                block()
                changed()
            }
        }
    }

    private fun fetchCover(url: String): Cover? = runCatching {
        val link = URL(url).openConnection() as HttpURLConnection
        try {
            link.connectTimeout = 8000
            link.readTimeout = 8000
            if (link.responseCode != 200) return null
            val data = link.inputStream.use { it.readBytes() }
            val image = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
            Cover(url, image, image.width, image.height, data.size.toLong())
        } finally {
            link.disconnect()
        }
    }.getOrNull()
}
