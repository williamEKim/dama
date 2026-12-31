package dev.wkim.dama.core

/** 시스템 폴더 선택기가 주는 문서 ID("primary:Music/담아")를 읽는다. */
data class FolderPath(val volume: Volume, val path: String) {
    enum class Volume { INTERNAL, SD_CARD }

    /** 내장 메모리일 때만 실제 경로를 안다. */
    fun file(name: String): String? =
        if (volume != Volume.INTERNAL) null
        else listOf("/storage/emulated/0", path, name).filter { it.isNotEmpty() }.joinToString("/")

    companion object {
        fun of(documentId: String): FolderPath {
            val volume = documentId.substringBefore(':')
            val path = documentId.substringAfter(':', "").trim('/')
            return when (volume) {
                "primary" -> FolderPath(Volume.INTERNAL, path)
                "home" -> FolderPath(Volume.INTERNAL, "Documents/$path".trim('/'))
                else -> FolderPath(Volume.SD_CARD, path)
            }
        }
    }
}
