package dev.wkim.dama.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

class HttpException(val code: Int) : IOException("HTTP $code")

object Fetch {
    fun text(url: String): String = open(url, 0).run {
        try {
            if (responseCode != 200) throw HttpException(responseCode)
            inputStream.use { it.readBytes().decodeToString() }
        } finally {
            disconnect()
        }
    }

    /**
     * [file]에 [size]바이트를 받는다. 연결이 끊기면 받은 곳부터 잇고, 진전 없이 [tries]번 실패하면 그만둔다.
     * 이미 받아 둔 부분이 있으면 거기서 시작한다. [onProgress]가 false를 돌려주면 멈춘다.
     */
    fun file(url: String, file: File, size: Long, tries: Int = 8, waitMs: Long = 3000, onProgress: (Long) -> Boolean): Boolean {
        if (file.length() > size) file.delete()
        var failed = 0
        while (file.length() < size) {
            val before = file.length()
            try {
                if (!part(url, file, before, onProgress)) return false
            } catch (e: IOException) {
                if (e is HttpException && e.code == 404) throw e
                failed = if (file.length() > before) 0 else failed + 1
                if (failed >= tries) throw e
                if (!onProgress(file.length())) return false
                Thread.sleep(waitMs)
            }
        }
        return true
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun part(url: String, file: File, from: Long, onProgress: (Long) -> Boolean): Boolean {
        val link = open(url, from)
        try {
            val code = link.responseCode
            if (code != 200 && code != 206) throw HttpException(code)
            // 서버가 이어받기를 무시하고 처음부터 보내면 파일도 처음부터 쓴다.
            var have = if (code == 206) from else 0
            FileOutputStream(file, code == 206).use { out ->
                link.inputStream.use { input ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        have += n
                        if (!onProgress(have)) return false
                    }
                }
            }
            if (have == from) throw IOException("empty response")
            return true
        } finally {
            link.disconnect()
        }
    }

    private fun open(url: String, from: Long) = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000
        readTimeout = 20000
        if (from > 0) setRequestProperty("Range", "bytes=$from-")
    }
}
