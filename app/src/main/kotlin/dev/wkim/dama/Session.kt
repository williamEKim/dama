package dev.wkim.dama

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import dev.wkim.dama.core.Choice
import dev.wkim.dama.core.Kind
import dev.wkim.dama.core.Link
import dev.wkim.dama.core.Playlist
import dev.wkim.dama.core.Problem
import dev.wkim.dama.core.Steps
import dev.wkim.dama.core.Video
import dev.wkim.dama.core.VideoException
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.Executors

class Cover(val url: String, val bitmap: Bitmap, val width: Int, val height: Int, val bytes: Long)

/** 실패 안내. [detail]은 yt-dlp가 남긴 원문. */
class Failure(val message: Int, val detail: String? = null)

/** 불러온 영상이나 재생목록과 고른 옵션. 화면이 다시 만들어져도 남는다. 값은 메인 스레드에서만 바꾼다. */
object Session {
    lateinit var engine: Engine
        private set

    /** 불러오는 중이면 안내 문구. */
    var busy: Int? = null
        private set
    var step = Steps.Step.START
        private set
    var failure: Failure? = null
        private set

    var video: Video? = null
        private set
    var cover: Cover? = null
        private set

    var playlist: Playlist? = null
        private set

    /** 재생목록에서 받을 영상의 순번. */
    var picked: Set<Int> = emptySet()
        private set

    /** 겹친 카드에 보일 썸네일. 앞의 것이 맨 위. */
    var stack: List<Bitmap> = emptyList()
        private set

    /** 불러온 영상 주소에 함께 들어 있던 재생목록. */
    var listUrl: String? = null
        private set

    var kind = Kind.MP3
        private set
    var withCover = true

    /** 이번에만 쓸 저장 위치. null이면 설정의 기본 위치를 따른다. */
    var folder: Folder? = null
        private set
    private val quality = HashMap<Kind, String>()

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

    val empty get() = video == null && playlist == null && busy == null && failure == null

    fun choices(): List<Choice> = video?.choices(kind) ?: playlist?.choices(kind, picked).orEmpty()

    fun choice(): Choice? {
        val list = choices()
        return list.firstOrNull { it.label == quality[kind] } ?: when (kind) {
            Kind.MP3 -> list.firstOrNull { it.kbps == 192 }
            Kind.MP4 -> list.firstOrNull { (it.side ?: 0) <= 1080 }
        } ?: list.firstOrNull()
    }

    fun pick(choice: Choice) {
        quality[kind] = choice.label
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

    fun pick(entries: Set<Int>) {
        picked = entries
        changed()
    }

    fun load(link: Link) {
        val old = turn
        val mine = ++turn
        busy = if (link.videoUrl == null) R.string.busy_list else R.string.busy_loading
        step = Steps.Step.START
        failure = null
        video = null
        cover = null
        playlist = null
        picked = emptySet()
        stack = emptyList()
        listUrl = link.listUrl
        folder = null
        quality.clear()
        changed()
        worker.execute {
            engine.stop("info-$old")
            try {
                // 받는 중에는 엔진을 바꿀 수 없어서 다음으로 미룬다.
                if (engine.stale && Downloads.queue.view().current == null) {
                    val message = busy
                    post(mine) { busy = R.string.busy_engine }
                    // 갱신에 실패해도 들어 있는 버전으로 계속한다.
                    runCatching { engine.update() }
                    post(mine) { busy = message }
                }
                val steps = Steps()
                val onLine = { line: String -> if (steps.read(line)) post(mine) { step = steps.step } }
                if (link.videoUrl != null) loadVideo(mine, link.videoUrl, onLine) else loadList(mine, link.listUrl!!, onLine)
            } catch (e: Exception) {
                post(mine) {
                    busy = null
                    failure = explain(e)
                }
            }
        }
    }

    private fun loadVideo(mine: Int, url: String, onLine: (String) -> Unit) {
        val found = engine.info(url, "info-$mine", onLine)
        post(mine) { step = Steps.Step.COVER }
        val image = firstCover(found)
        post(mine) {
            video = found
            cover = image
            if (found.choices(kind).isEmpty()) kind = if (kind == Kind.MP3) Kind.MP4 else Kind.MP3
            busy = null
        }
    }

    private fun loadList(mine: Int, url: String, onLine: (String) -> Unit) {
        val found = engine.list(url, "info-$mine", onLine)
        post(mine) { step = Steps.Step.COVER }
        val images = found.entries.mapNotNull { it.thumbnail }.take(3).mapNotNull { fetchCover(it)?.bitmap }
        post(mine) {
            playlist = found
            picked = found.entries.indices.toSet()
            stack = images
            busy = null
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

    fun explain(e: Throwable): Failure {
        if (e is VideoException) {
            return Failure(
                when (e.problem) {
                    Problem.NOT_FOUND -> R.string.error_link
                    Problem.EMPTY_LIST -> R.string.error_empty_list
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
            has("try again later", "rate-limit", "HTTP Error 429") -> R.string.error_limit
            has("confirm your age", "age-restricted") -> R.string.error_age
            has("private video", "playlist does not exist", "playlist is private") -> R.string.error_private
            has("video unavailable", "not available", "has been removed") -> R.string.error_unavailable
            has("resolve", "timed out", "network is unreachable", "connection") -> R.string.error_network
            has("no space left", "ENOSPC") -> R.string.error_space
            else -> R.string.error_other
        }
        return Failure(message, line.removePrefix("ERROR:").trim().take(400).ifEmpty { null })
    }

    private fun changed() = listeners.toList().forEach { it() }

    /** 그 사이 다른 주소를 불러왔으면 버린다. */
    private fun post(owner: Int, block: () -> Unit) {
        main.post {
            if (owner == turn) {
                block()
                changed()
            }
        }
    }

    /** 실제로 받아지는 가장 큰 표지. */
    fun firstCover(video: Video): Cover? = video.covers.take(8).firstNotNullOfOrNull { fetchCover(it) }

    private fun fetchCover(url: String): Cover? = runCatching {
        val link = URI(url).toURL().openConnection() as HttpURLConnection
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
