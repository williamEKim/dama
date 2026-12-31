package dev.wkim.dama.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.random.Random

class ReleaseTest {
    private val body = "## 한국어\\n\\n- 하나\\n- 둘\\n\\n## English\\n\\n- One"
    private fun asset(name: String) = """{"name":"$name","size":10,"browser_download_url":"https://x/$name"}"""
    private fun json(assets: String) = """{"tag_name":"v0.10.0","body":"$body","assets":[$assets]}"""

    @Test fun `릴리스를 읽고 언어별로 나눈다`() {
        val r = Release.parse(json(asset("dama.apk") + "," + asset("SHA256SUMS")))!!
        assertEquals("0.10.0", r.version)
        assertEquals("- 하나\n- 둘", r.notes(true))
        assertEquals("- One", r.notes(false))
        assertEquals("그냥 글", r.copy(notes = "그냥 글").notes(true))
        assertEquals(r, Release.load(r.save()))
        assertNull(Release.parse(json(asset("other.zip"))))
    }

    @Test fun `버전은 숫자로 비교한다`() {
        val r = Release("0.10.0", "", "", 1, "")
        assertTrue(r.isNewerThan("0.9.9"))
        assertFalse(r.isNewerThan("0.10.0"))
        assertFalse(r.isNewerThan("0.10.1"))
        assertFalse(r.isNewerThan("1.0"))
    }

    @Test fun `체크섬 줄을 찾는다`() {
        val a = "a".repeat(64)
        assertEquals(a, Release.sum("${"b".repeat(64)}  other.apk\n$a  dama.apk\n"))
        assertNull(Release.sum("$a  other.apk"))
        assertNull(Release.sum("1234  dama.apk"))
    }

    /** 두 번 끊기는 서버에서 이어받는다. */
    private fun serve(data: ByteArray, drops: Int, range: Boolean = true, run: (String, MutableList<Long>) -> Unit) {
        val asked = mutableListOf<Long>()
        val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { socket.use { answer(it, data, drops, range, asked) } }
            }
        }
        server.use { run("http://127.0.0.1:${it.localPort}/a", asked) }
    }

    private fun answer(socket: Socket, data: ByteArray, drops: Int, range: Boolean, asked: MutableList<Long>) {
        val head = socket.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }
        val out = socket.getOutputStream()
        if (!head[0].startsWith("GET /a ")) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val from = head.firstOrNull { it.startsWith("Range:") }?.substringAfter("bytes=")?.removeSuffix("-")?.toLong() ?: 0
        asked += from
        val start = if (range) from.toInt() else 0
        val status = if (range && from > 0) "206 Partial Content" else "200 OK"
        out.write("HTTP/1.1 $status\r\nContent-Length: ${data.size - start}\r\nConnection: close\r\n\r\n".toByteArray())
        val end = if (asked.size <= drops) minOf(start + 100_000, data.size) else data.size
        out.write(data, start, end - start)
        out.flush()
    }

    @Test fun `끊긴 곳부터 이어받는다`() = serve(Random(1).nextBytes(500_000), 2) { url, asked ->
        val file = File.createTempFile("dama", ".part").apply { delete() }
        val data = Random(1).nextBytes(500_000)
        assertTrue(Fetch.file(url, file, 500_000, waitMs = 1) { true })
        assertArrayEquals(data, file.readBytes())
        assertEquals(3, asked.size)
        assertTrue(asked[1] > 0 && asked[2] > asked[1])
        file.delete()
    }

    @Test fun `이어받기를 모르는 서버면 처음부터 쓴다`() = serve(Random(1).nextBytes(300_000), 1, range = false) { url, _ ->
        val file = File.createTempFile("dama", ".part").apply { delete() }
        assertTrue(Fetch.file(url, file, 300_000, waitMs = 1) { true })
        assertArrayEquals(Random(1).nextBytes(300_000), file.readBytes())
        file.delete()
    }

    @Test fun `취소하면 받은 부분을 남기고 멈춘다`() = serve(Random(1).nextBytes(500_000), 0) { url, _ ->
        val file = File.createTempFile("dama", ".part").apply { delete() }
        assertFalse(Fetch.file(url, file, 500_000, waitMs = 1) { it < 200_000 })
        assertTrue(file.length() in 1 until 500_000)
        file.delete()
    }

    @Test fun `없는 주소는 바로 그만둔다`() = serve(ByteArray(1), 0) { url, _ ->
        val file = File.createTempFile("dama", ".part").apply { delete() }
        try {
            Fetch.file(url.removeSuffix("a") + "none", file, 10, waitMs = 1) { true }
            fail()
        } catch (e: HttpException) {
            assertEquals(404, e.code)
        }
    }

    @Test fun `해시를 계산한다`() {
        val file = File.createTempFile("dama", ".txt").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Fetch.sha256(file))
        file.delete()
    }
}
