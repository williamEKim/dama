package dev.wkim.dama

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import dev.wkim.dama.core.Choice
import dev.wkim.dama.core.Command
import dev.wkim.dama.core.Kind
import dev.wkim.dama.core.Playlist
import dev.wkim.dama.core.Video
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** 앱에 들어 있는 yt-dlp와 ffmpeg를 다룬다. 모든 함수는 백그라운드 스레드에서 부른다. */
class Engine(private val context: Context) {
    private val prefs = context.getSharedPreferences("engine", Context.MODE_PRIVATE)
    private val cache = File(context.cacheDir, "yt-dlp").absolutePath

    // 쓰는 중에 yt-dlp 파일이 교체되지 않게 한다.
    private val lock = ReentrantReadWriteLock()

    val version: String? get() = YoutubeDL.version(context)

    /** 첫 실행이거나 며칠 지났으면 yt-dlp를 갱신해야 하는지. */
    val stale: Boolean
        get() = System.currentTimeMillis() - prefs.getLong(CHECKED, 0) > TimeUnit.DAYS.toMillis(3)

    @Synchronized
    fun prepare() {
        YoutubeDL.init(context)
        FFmpeg.init(context)
    }

    fun update() {
        prepare()
        lock.write { YoutubeDL.updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE) }
        prefs.edit().putLong(CHECKED, System.currentTimeMillis()).apply()
    }

    fun info(url: String, processId: String, onLine: (String) -> Unit): Video = Video(url, read(url, processId, onLine))

    fun list(url: String, processId: String, onLine: (String) -> Unit): Playlist = Playlist(read(url, processId, onLine))

    private fun read(url: String, processId: String, onLine: (String) -> Unit): JSONObject {
        prepare()
        val out = lock.read {
            YoutubeDL.execute(request(listOf(url), Command.info(cache)), processId) { _, _, line -> onLine(line) }.out
        }
        return JSONObject(Command.json(out))
    }

    /** [folder]에 완성된 파일 하나를 만들고 돌려준다. */
    fun download(
        video: Video, kind: Kind, choice: Choice, title: String, artist: String, cover: String?, album: String?,
        folder: File, processId: String, onLine: (String) -> Unit,
    ): File {
        prepare()
        folder.deleteRecursively()
        folder.mkdirs()
        val info = File(folder, "info.json").apply { writeText(video.edited(title, artist, cover, album)) }
        val options = Command.download(kind, choice, info.absolutePath, folder.absolutePath, cache, cover != null)
        lock.read {
            YoutubeDL.execute(request(emptyList(), options), processId) { _, _, line -> onLine(line) }
        }
        return File(folder, "out.${kind.ext}").takeIf { it.length() > 0 } ?: error("output file is missing")
    }

    fun stop(processId: String) {
        YoutubeDL.destroyProcessById(processId)
    }

    private fun request(urls: List<String>, options: List<Pair<String, String?>>) = YoutubeDLRequest(urls).apply {
        for ((name, value) in options) if (value == null) addOption(name) else addOption(name, value)
    }

    private companion object {
        const val CHECKED = "checkedAt"
    }
}
