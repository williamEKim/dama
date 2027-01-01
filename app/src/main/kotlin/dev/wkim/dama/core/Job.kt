package dev.wkim.dama.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * 받을 파일 하나. 화면에서 이미 읽은 영상이면 [video]가 있고, 재생목록 영상이면 받을 차례에 읽는다.
 * [exact]는 영상에서 고른 품질 이름, 없으면 [kbps]나 [side]에 가장 가까운 품질을 쓴다.
 * 제목·아티스트·표지가 null이면 영상의 값을 쓴다.
 */
data class Job(
    val url: String, val name: String, val kind: Kind,
    val exact: String? = null, val kbps: Int? = null, val side: Int? = null,
    val title: String? = null, val artist: String? = null, val album: String? = null,
    val withCover: Boolean = true, val coverUrl: String? = null,
    val tree: String? = null, val subfolder: String? = null,
) {
    /** 저장하지 않는다. 받는 주소는 몇 시간 뒤 만료된다. */
    @Transient var video: Video? = null

    fun choose(video: Video): Choice? {
        val list = video.choices(kind)
        return when {
            exact != null -> list.firstOrNull { it.label == exact }
            kind == Kind.MP3 -> list.firstOrNull { it.kbps == kbps }
            // 화질은 높은 것부터 있다. 고른 화질 이하에서 가장 높은 것, 없으면 가장 낮은 것.
            else -> list.firstOrNull { (it.side ?: 0) <= (side ?: 0) } ?: list.lastOrNull()
        }
    }

    private fun save() = JSONObject().apply {
        put("url", url); put("name", name); put("kind", kind.name); put("withCover", withCover)
        put("exact", exact); put("kbps", kbps); put("side", side); put("title", title); put("artist", artist)
        put("album", album); put("coverUrl", coverUrl); put("tree", tree); put("subfolder", subfolder)
    }

    companion object {
        fun save(jobs: List<Job>): String = JSONArray().also { a -> jobs.forEach { a.put(it.save()) } }.toString()

        fun load(text: String): List<Job> = JSONArray(text).objects().map { j ->
            fun s(key: String) = if (j.isNull(key)) null else j.getString(key)
            fun n(key: String) = if (j.isNull(key)) null else j.getInt(key)
            Job(
                j.getString("url"), j.getString("name"), Kind.valueOf(j.getString("kind")),
                s("exact"), n("kbps"), n("side"), s("title"), s("artist"), s("album"),
                j.getBoolean("withCover"), s("coverUrl"), s("tree"), s("subfolder"),
            )
        }
    }
}
