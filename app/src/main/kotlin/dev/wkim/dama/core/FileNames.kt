package dev.wkim.dama.core

object FileNames {
    private const val MAX_BYTES = 180
    private const val BAD = "\\/:*?\"<>|"
    private const val GOOD = "⧹⧸：＊？＂＜＞｜"

    /** 안드로이드 저장소에서 쓸 수 없는 글자를 비슷한 모양으로 바꾸고 길이를 제한한다. */
    fun safe(name: String): String {
        val replaced = buildString {
            for (c in name) {
                val i = BAD.indexOf(c)
                append(if (i >= 0) GOOD[i] else if (c.isISOControl()) ' ' else c)
            }
        }.replace(Regex("\\s+"), " ").trim().trimStart('.')

        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < replaced.length) {
            val cp = replaced.codePointAt(i)
            val s = String(Character.toChars(cp))
            bytes += s.toByteArray().size
            if (bytes > MAX_BYTES) break
            out.append(s)
            i += s.length
        }
        return out.toString().trimEnd(' ', '.').ifEmpty { "download" }
    }
}
