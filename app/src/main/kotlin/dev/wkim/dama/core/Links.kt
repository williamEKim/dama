package dev.wkim.dama.core

import java.net.URI

object Links {
    private val url = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val hosts = listOf("youtube.com", "youtu.be", "youtube-nocookie.com")

    /** 공유 문구나 붙여 넣은 글에서 첫 유튜브 주소를 찾는다. 없으면 null. */
    fun find(text: String): String? = url.findAll(text).map { it.value }.firstOrNull(::isYouTube)

    private fun isYouTube(link: String): Boolean {
        val host = runCatching { URI(link).host }.getOrNull()?.lowercase() ?: return false
        return hosts.any { host == it || host.endsWith(".$it") }
    }
}
