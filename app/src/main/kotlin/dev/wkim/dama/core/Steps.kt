package dev.wkim.dama.core

/** yt-dlp 출력에서 정보를 읽는 단계를 알아낸다. 단계는 뒤로 가지 않는다. */
class Steps {
    enum class Step(val percent: Int) { START(4), PAGE(15), PLAYER(35), SOLVE(60), FORMATS(85), COVER(95), LIST(40) }

    var step = Step.START
        private set

    /** 화면에 보일 단계가 바뀌었으면 true. */
    fun read(line: String): Boolean {
        val text = line.trim()
        if (!text.startsWith("[")) return false
        val found = when {
            text.startsWith("[youtube:tab]") || text.startsWith("[youtube:playlist]") -> Step.LIST
            "Solving JS" in text || "[jsc" in text -> Step.SOLVE
            "m3u8" in text || "MPD" in text || "format(s)" in text -> Step.FORMATS
            "API JSON" in text || "client config" in text || "Downloading player" in text -> Step.PLAYER
            "Extracting URL" in text || "Downloading webpage" in text -> Step.PAGE
            else -> return false
        }
        return to(found)
    }

    fun to(next: Step): Boolean {
        if (next.percent <= step.percent) return false
        step = next
        return true
    }
}
