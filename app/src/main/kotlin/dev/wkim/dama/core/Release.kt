package dev.wkim.dama.core

import org.json.JSONObject

/** GitHub에 공개된 버전 하나. */
data class Release(
    val version: String, val apkUrl: String, val sumsUrl: String, val bytes: Long, val notes: String,
) {
    /** 릴리스 글에서 그 언어 부분만 꺼낸다. 나눠 쓰지 않은 글이면 전체를 돌려준다. */
    fun notes(korean: Boolean): String {
        val wanted = if (korean) KOREAN else ENGLISH
        val lines = notes.lines()
        val start = lines.indexOfFirst { it.trim() == wanted }
        if (start < 0) return notes.trim()
        return lines.drop(start + 1).takeWhile { !it.startsWith("## ") }.joinToString("\n").trim()
    }

    fun isNewerThan(current: String): Boolean {
        val a = numbers(version)
        val b = numbers(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val diff = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (diff != 0) return diff > 0
        }
        return false
    }

    fun save(): String = JSONObject().put("version", version).put("apk", apkUrl).put("sums", sumsUrl)
        .put("bytes", bytes).put("notes", notes).toString()

    companion object {
        const val APK = "dama.apk"
        const val SUMS = "SHA256SUMS"
        private const val KOREAN = "## 한국어"
        private const val ENGLISH = "## English"

        private fun numbers(version: String) =
            version.removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }

        fun load(text: String): Release = JSONObject(text).run {
            Release(getString("version"), getString("apk"), getString("sums"), getLong("bytes"), getString("notes"))
        }

        /** GitHub API의 releases/latest 응답을 읽는다. 앱 파일이 없는 릴리스면 null. */
        fun parse(text: String): Release? {
            val json = JSONObject(text)
            val list = json.optJSONArray("assets") ?: return null
            val assets = (0 until list.length()).map { list.getJSONObject(it) }.associateBy { it.optString("name") }
            val apk = assets[APK] ?: return null
            val sums = assets[SUMS] ?: return null
            return Release(
                json.getString("tag_name").removePrefix("v"),
                apk.getString("browser_download_url"), sums.getString("browser_download_url"),
                apk.getLong("size"), if (json.isNull("body")) "" else json.optString("body"),
            )
        }

        /** SHA256SUMS에서 APK 줄의 값을 찾는다. */
        fun sum(text: String): String? = text.lines().map { it.trim().split(Regex("\\s+\\*?")) }
            .firstOrNull { it.size == 2 && it[1] == APK }?.get(0)?.lowercase()?.takeIf { it.length == 64 }
    }
}
