package dev.wkim.dama.core

import org.json.JSONObject
import kotlin.math.ceil

data class Entry(val url: String, val title: String, val seconds: Long, val thumbnail: String?)

/** 재생목록을 한 번에 읽은 결과. 화질별 크기는 들어 있지 않아 길이로 추정한다. */
class Playlist(json: JSONObject) {
    val title: String = json.text("title") ?: "playlist"
    val entries: List<Entry>

    /** 비공개이거나 삭제되어 처음부터 뺀 영상 수. */
    val hidden: Int

    init {
        if (json.text("_type") != "playlist") throw VideoException(Problem.NOT_FOUND)
        val all = json.optJSONArray("entries").objects()
        entries = all.filter { it.text("id") != null && it.text("title") !in GONE }.map { e ->
            Entry(
                url = "https://www.youtube.com/watch?v=" + e.getString("id"),
                title = e.text("title") ?: e.getString("id"),
                seconds = e.number("duration")?.toLong() ?: 0,
                thumbnail = e.optJSONArray("thumbnails").objects()
                    .sortedBy { it.optInt("width", 0) }
                    .let { list -> list.firstOrNull { it.optInt("width", 0) >= 320 } ?: list.lastOrNull() }
                    ?.text("url"),
            )
        }
        hidden = all.size - entries.size
        if (entries.isEmpty()) throw VideoException(Problem.EMPTY_LIST)
    }

    /** 고른 영상 전체의 예상 크기를 붙인 품질 목록. */
    fun choices(kind: Kind, picked: Set<Int>): List<Choice> {
        val seconds = entries.filterIndexed { i, _ -> i in picked }.sumOf { it.seconds }
        fun total(kbps: Int) = (kbps * 125L * seconds).takeIf { it > 0 }
        return if (kind == Kind.MP3) {
            Video.MP3_KBPS.map { Choice("${it}kbps", "", "", null, total(it), kbps = it) }
        } else {
            MP4_KBPS.map { (side, kbps) -> Choice("${side}p", "", "", null, total(kbps + SOUND_KBPS), side = side) }
        }
    }

    companion object {
        private val GONE = listOf("[Private video]", "[Deleted video]")
        private const val SOUND_KBPS = 130

        /** 화질별 평균 비트레이트. 영상마다 크게 달라 어림값으로만 쓴다. */
        private val MP4_KBPS = listOf(2160 to 14000, 1440 to 7000, 1080 to 2500, 720 to 1300, 480 to 700, 360 to 400)

        /** 영상 사이에 쉬는 시간(초). yt-dlp의 sleep 설정과 같다. */
        val REST = 10..20
        private const val READ = 20
        const val MANY = 50

        /** 읽는 시간과 쉬는 시간만 더한 최소 시간(분). 10분이 넘으면 5분 단위로 올린다. */
        fun minutes(count: Int): Int {
            val seconds = count * READ + (count - 1) * (REST.first + REST.last) / 2
            val exact = ceil(seconds / 60.0).toInt()
            return if (exact <= 10) exact else ceil(exact / 5.0).toInt() * 5
        }
    }
}
