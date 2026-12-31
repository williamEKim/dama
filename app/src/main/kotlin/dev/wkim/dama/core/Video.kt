package dev.wkim.dama.core

import org.json.JSONArray
import org.json.JSONObject

enum class Kind(val ext: String, val mime: String) {
    MP3("mp3", "audio/mpeg"),
    MP4("mp4", "video/mp4"),
}

enum class Problem { PLAYLIST, LIVE, NO_FORMATS }

class VideoException(val problem: Problem) : Exception(problem.name)

/**
 * 품질 선택지 하나.
 * [downloadBytes]는 받는 양(진행률 계산용), [resultBytes]는 저장될 파일의 예상 크기.
 */
data class Choice(
    val label: String,
    val detail: String,
    val format: String,
    val downloadBytes: Long?,
    val resultBytes: Long?,
    val kbps: Int? = null,
)

/** yt-dlp가 돌려준 영상 정보(JSON)를 앱에서 쓰는 모양으로 읽는다. */
class Video(val url: String, private val json: JSONObject) {
    val title: String = json.text("title") ?: "video"
    val channel: String = json.text("channel") ?: json.text("uploader") ?: ""
    val artist: String = (json.text("artist") ?: json.names("artists") ?: channel).removeSuffix(" - Topic")
    val seconds: Long = json.optDouble("duration", 0.0).let { if (it.isNaN()) 0 else it.toLong() }

    /** 표지 후보. 변환이 필요 없는 jpg를 먼저, 그 안에서는 큰 것을 먼저 둔다. */
    val covers: List<String> = json.optJSONArray("thumbnails").objects()
        .mapNotNull { it.text("url") }
        .filter { it.startsWith("https://") }
        .reversed()
        .sortedBy { if (it.substringBefore('?').endsWith(".jpg", ignoreCase = true)) 0 else 1 }

    val sourceKbps: Int?
    val audio: List<Choice>
    val video: List<Choice>

    init {
        if (json.text("_type") == "playlist") throw VideoException(Problem.PLAYLIST)
        if (json.optBoolean("is_live") || json.text("live_status") in listOf("is_live", "is_upcoming")) {
            throw VideoException(Problem.LIVE)
        }

        // yt-dlp는 나쁜 것부터 좋은 것 순서로 준다. 같은 조건이면 뒤쪽이 낫다.
        val formats = json.optJSONArray("formats").objects()
            .filter { it.text("format_id") != null && !it.optBoolean("has_drm") }
        val sounds = formats.filter { it.has("acodec", true) && it.has("vcodec", false) }
        val pictures = formats.filter { it.has("vcodec", true) && it.side() > 0 }

        // 음성만 따로 없으면 가장 작은 합본 영상에서 소리를 뽑는다.
        val sound = sounds.lastOrNull() ?: pictures.firstOrNull { it.has("acodec", true) }
        sourceKbps = sound?.let { it.number("abr") ?: it.number("tbr") }?.toInt()?.takeIf { sounds.isNotEmpty() }
        audio = if (sound == null) emptyList() else MP3_KBPS.map { kbps ->
            Choice(
                label = "${kbps}kbps",
                detail = "",
                format = sound.getString("format_id"),
                downloadBytes = sound.bytes(),
                resultBytes = (kbps * 125L * seconds).takeIf { it > 0 },
                kbps = kbps,
            )
        }

        val aac = sounds.lastOrNull { it.text("ext") == "m4a" } ?: sounds.lastOrNull()
        video = pictures
            .filter { it.has("acodec", true) || aac != null }
            .groupBy { it.side() }
            .toSortedMap(reverseOrder())
            .map { (side, list) ->
                val best = list.minOf { it.rank() }
                val v = list.last { it.rank() == best }
                val a = if (v.has("acodec", true)) null else aac
                val size = v.bytes()?.let { vb -> if (a == null) vb else a.bytes()?.plus(vb) }
                val fps = v.number("fps")?.toInt() ?: 0
                Choice(
                    label = "${side}p" + if (fps > 30) " $fps" else "",
                    detail = v.codecName(),
                    format = listOfNotNull(v, a).joinToString("+") { it.getString("format_id") },
                    downloadBytes = size,
                    resultBytes = size,
                )
            }
        if (audio.isEmpty() && video.isEmpty()) throw VideoException(Problem.NO_FORMATS)
    }

    fun choices(kind: Kind) = if (kind == Kind.MP3) audio else video

    /**
     * 다운로드에 넘길 정보. 제목·아티스트는 meta_ 항목으로 넣어 그대로 태그가 되게 한다.
     * webpage_url을 빼면 실패했을 때 yt-dlp가 편집 내용을 버리고 다시 읽는 일이 없다.
     */
    fun edited(title: String, artist: String, cover: String?): String {
        val copy = JSONObject(json.toString())
        for (key in DROP) copy.remove(key)
        copy.put("meta_title", title)
        copy.put("meta_artist", artist)
        copy.put("meta_purl", url)
        copy.put("meta_comment", url)
        copy.remove("thumbnail")
        copy.put("thumbnails", JSONArray().apply { cover?.let { put(JSONObject().put("id", "0").put("url", it)) } })
        return copy.toString()
    }

    private fun JSONObject.bytes(): Long? {
        val known = number("filesize") ?: number("filesize_approx")
        if (known != null) return known.toLong()
        val kbps = number("tbr") ?: return null
        return (kbps * 125 * seconds).toLong().takeIf { it > 0 }
    }

    private companion object {
        val MP3_KBPS = listOf(320, 256, 192, 128)
        val DROP = listOf(
            "webpage_url", "original_url", "automatic_captions", "subtitles", "requested_subtitles",
            "requested_formats", "requested_downloads", "heatmap", "_filename", "filename",
        )

        /** 작을수록 먼저 고른다: SDR, 일반 전송, 영상 전용, 호환성 좋은 코덱 순. */
        fun JSONObject.rank(): Int {
            val hdr = if ((text("dynamic_range") ?: "SDR") == "SDR") 0 else 1
            val stream = if (text("protocol").orEmpty().startsWith("m3u8")) 1 else 0
            val merged = if (has("acodec", true)) 1 else 0
            val codec = when (codecName()) { "H.264" -> 0; "VP9" -> 1; "AV1" -> 2; else -> 3 }
            return hdr * 1000 + stream * 100 + merged * 10 + codec
        }

        fun JSONObject.codecName(): String {
            val c = text("vcodec").orEmpty()
            return when {
                c.startsWith("avc") || c.startsWith("h264") -> "H.264"
                c.startsWith("vp9") || c.startsWith("vp09") -> "VP9"
                c.startsWith("av01") -> "AV1"
                else -> c.substringBefore('.')
            }
        }

        /** 세로 영상도 1080p처럼 부르도록 짧은 변을 쓴다. */
        fun JSONObject.side(): Int {
            val w = optInt("width", 0)
            val h = optInt("height", 0)
            return if (w > 0 && h > 0) minOf(w, h) else h
        }

        fun JSONObject.has(codec: String, wanted: Boolean): Boolean {
            val c = text(codec) ?: return !wanted
            return (c != "none") == wanted
        }

        // 안드로이드의 optString은 JSON null을 "null" 글자로 돌려준다.
        fun JSONObject.text(key: String): String? =
            if (isNull(key)) null else optString(key).trim().ifEmpty { null }

        fun JSONObject.number(key: String): Double? =
            if (isNull(key)) null else optDouble(key).takeIf { !it.isNaN() && it > 0 }

        fun JSONObject.names(key: String): String? =
            optJSONArray(key)?.let { a -> (0 until a.length()).joinToString(", ") { a.optString(it) } }?.ifEmpty { null }

        fun JSONArray?.objects(): List<JSONObject> =
            if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    }
}
