package dev.wkim.dama.core

/** yt-dlp에 넘길 옵션. 값이 없는 옵션은 null. */
object Command {
    fun info(cache: String): List<Pair<String, String?>> = listOf(
        "--ignore-config" to null,
        "--dump-single-json" to null,
        "--no-quiet" to null, // 단계 표시에 쓴다. JSON은 마지막 줄에 나온다.
        "--flat-playlist" to null,
        "--no-playlist" to null,
        "--no-warnings" to null,
        "--socket-timeout" to "20",
        "--cache-dir" to cache,
    )

    /** 출력의 마지막 JSON 줄. 앞쪽은 진행 메시지다. */
    fun json(output: String): String =
        output.lineSequence().lastOrNull { it.startsWith("{") } ?: throw IllegalStateException("no video info in the output")

    fun download(
        kind: Kind, choice: Choice, infoFile: String, folder: String, cache: String, cover: Boolean,
    ): List<Pair<String, String?>> = buildList {
        add("--ignore-config" to null)
        add("--load-info-json" to infoFile)
        add("--format" to choice.format)
        add("--output" to "$folder/out.%(ext)s")
        add("--no-mtime" to null)
        add("--newline" to null)
        add("--progress-template" to Progress.TEMPLATE)
        add("--socket-timeout" to "20")
        add("--cache-dir" to cache)
        add("--embed-metadata" to null)
        if (cover) {
            add("--embed-thumbnail" to null)
            add("--convert-thumbnails" to "jpg")
        }
        if (kind == Kind.MP3) {
            add("--extract-audio" to null)
            add("--audio-format" to "mp3")
            add("--audio-quality" to "${choice.kbps}K")
        } else {
            add("--merge-output-format" to "mp4")
            add("--remux-video" to "mp4")
        }
    }
}
