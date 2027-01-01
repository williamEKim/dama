package dev.wkim.dama.core

import java.net.URI

/** 불러올 주소. 영상 주소에 재생목록이 함께 들어 있으면 [listUrl]도 채운다. */
data class Link(val videoUrl: String?, val listUrl: String?)

object Links {
    private val url = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val hosts = listOf("youtube.com", "youtu.be", "youtube-nocookie.com")
    private val listId = Regex("[A-Za-z0-9_-]{10,}")

    /** 공유 문구나 붙여 넣은 글에서 첫 유튜브 주소를 찾는다. 없으면 null. */
    fun find(text: String): String? = url.findAll(text).map { it.value }.firstOrNull { host(it) != null }

    /** 글에서 찾은 주소가 영상인지 재생목록인지 가린다. */
    fun parse(text: String): Link? {
        val link = find(text) ?: return null
        val uri = URI(link)
        val query = uri.rawQuery.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val list = query["list"]?.takeIf { listId.matches(it) && !endless(it) }
            ?.let { "https://www.youtube.com/playlist?list=$it" }
        val playlistPage = uri.path.orEmpty().trimEnd('/') == "/playlist"
        return if (playlistPage && list != null) Link(null, list) else Link(link, list)
    }

    /** 유튜브가 자동으로 만드는 믹스는 끝이 없다. RDCLAK은 유튜브 뮤직이 편집한 보통 재생목록이다. */
    private fun endless(id: String) = id.startsWith("UL") || (id.startsWith("RD") && !id.startsWith("RDCLAK"))

    private fun host(link: String): String? {
        val host = runCatching { URI(link).host }.getOrNull()?.lowercase() ?: return null
        return host.takeIf { hosts.any { h -> host == h || host.endsWith(".$h") } }
    }
}
