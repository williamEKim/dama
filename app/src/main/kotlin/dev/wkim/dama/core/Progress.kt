package dev.wkim.dama.core

/** yt-dlp 출력 줄을 읽어 여러 파일(영상 + 음성)을 하나의 진행률로 합친다. */
class Progress(private val expected: Long?) {
    var percent: Int? = null
        private set
    var speed: Long? = null
        private set
    var converting = false
        private set

    private var finished = 0L
    private var last = 0L

    /** 화면에 보일 내용이 바뀌었으면 true. */
    fun read(line: String): Boolean {
        val text = line.trim()
        if (!text.startsWith(TAG)) {
            if (converting || CONVERT.none { text.startsWith(it) }) return false
            converting = true
            percent = null
            speed = null
            return true
        }
        val part = text.removePrefix(TAG).split('|')
        val now = part.getOrNull(0)?.toDoubleOrNull()?.toLong() ?: return false
        val total = part.getOrNull(1)?.toDoubleOrNull()?.toLong() ?: part.getOrNull(2)?.toDoubleOrNull()?.toLong()
        if (now < last) finished += last // 다음 파일로 넘어갔다
        last = now
        speed = part.getOrNull(3)?.toDoubleOrNull()?.toLong()
        val whole = expected ?: total
        percent = if (whole != null && whole > 0) {
            val done = if (expected != null) finished + now else now
            // 예상치라서 끝나기 전에 100이 되지 않게 한다.
            maxOf(if (expected != null) percent ?: 0 else 0, (done * 100 / whole).toInt().coerceIn(0, 99))
        } else null
        return true
    }

    companion object {
        private const val TAG = "DAMA|"
        private val CONVERT = listOf("[ExtractAudio]", "[Merger]", "[Metadata]", "[EmbedThumbnail]", "[VideoRemuxer]")
        const val TEMPLATE = "download:DAMA|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|" +
            "%(progress.total_bytes_estimate)s|%(progress.speed)s"
    }
}
