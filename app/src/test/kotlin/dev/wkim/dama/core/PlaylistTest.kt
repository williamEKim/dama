package dev.wkim.dama.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PlaylistTest {
    private val list = "PLabcdefghijkl"
    private val page = "https://www.youtube.com/playlist?list=$list"

    @Test fun `주소를 보고 영상과 재생목록을 가린다`() {
        assertEquals(Link(null, page), Links.parse("이거 들어봐 https://youtube.com/playlist?list=$list&si=x"))
        assertEquals(Link(null, page), Links.parse("https://music.youtube.com/playlist?list=$list"))
        val both = "https://www.youtube.com/watch?v=abc&list=$list&index=3"
        assertEquals(Link(both, page), Links.parse(both))
        assertEquals(Link("https://youtu.be/abc", null), Links.parse("https://youtu.be/abc"))
        assertEquals(page, Links.parse("https://youtu.be/abc?list=$list")!!.listUrl)
    }

    @Test fun `믹스는 영상 하나로 본다`() {
        assertNull(Links.parse("https://www.youtube.com/watch?v=abc&list=RDabcdefghijk")!!.listUrl)
        assertTrue(Links.parse("https://music.youtube.com/playlist?list=RDCLAK5uy_abcdefg")!!.videoUrl == null)
        assertNull(Links.parse("https://www.youtube.com/watch?v=a&list=--exec")!!.listUrl)
        assertNull(Links.parse("https://example.com/playlist?list=$list"))
    }

    private fun entry(id: String, title: String, seconds: Any) = JSONObject().put("id", id).put("title", title)
        .put("duration", seconds).put("thumbnails", JSONArray()
            .put(JSONObject().put("url", "https://i/big").put("width", 1280))
            .put(JSONObject().put("url", "https://i/mid").put("width", 336))
            .put(JSONObject().put("url", "https://i/small").put("width", 168)))

    private fun playlist(vararg e: JSONObject) = Playlist(
        JSONObject().put("_type", "playlist").put("title", "모음").put("entries", JSONArray().also { a -> e.forEach(a::put) }),
    )

    @Test fun `볼 수 없는 영상은 빼고 고른 것만 더한다`() {
        val p = playlist(
            entry("a", "하나", 100), entry("b", "[Private video]", JSONObject.NULL),
            entry("c", "둘", 300), entry("d", "길이 없음", JSONObject.NULL),
        )
        assertEquals(listOf("하나", "둘", "길이 없음"), p.entries.map { it.title })
        assertEquals(1, p.hidden)
        assertEquals("https://i/mid", p.entries[0].thumbnail)
        assertEquals("https://www.youtube.com/watch?v=a", p.entries[0].url)
        assertEquals(192 * 125L * 400, p.choices(Kind.MP3, setOf(0, 1, 2)).first { it.kbps == 192 }.resultBytes)
        assertEquals(192 * 125L * 100, p.choices(Kind.MP3, setOf(0)).first { it.kbps == 192 }.resultBytes)
        assertEquals(2630 * 125L * 400, p.choices(Kind.MP4, setOf(0, 1)).first { it.side == 1080 }.resultBytes)
        assertNull(p.choices(Kind.MP4, emptySet())[0].resultBytes)
    }

    @Test fun `빈 재생목록은 이유를 알린다`() {
        try { playlist(entry("b", "[Deleted video]", 0)); fail() } catch (e: VideoException) { assertEquals(Problem.EMPTY_LIST, e.problem) }
    }

    @Test fun `최소 시간`() {
        assertEquals(1, Playlist.minutes(2))
        assertEquals(6, Playlist.minutes(10))
        assertEquals(15, Playlist.minutes(24))
        assertEquals(60, Playlist.minutes(100))
    }

    private fun job(name: String) = Job("https://youtu.be/$name", name, Kind.MP4, side = 720, tree = "content://x", album = "모음")

    @Test fun `남은 작업을 저장했다 되살린다`() {
        val jobs = listOf(job("a"), Job("u", "n", Kind.MP3, "192kbps", 192, title = "제목", artist = "", withCover = false))
        assertEquals(jobs, Job.load(Job.save(jobs)))
    }

    private fun video(vararg sides: Int) = Video("u", JSONObject().put("duration", 10).put("formats", JSONArray().also { a ->
        a.put(JSONObject().put("format_id", "140").put("acodec", "mp4a").put("vcodec", "none").put("ext", "m4a"))
        sides.forEach { a.put(JSONObject().put("format_id", "v$it").put("vcodec", "avc1").put("acodec", "none").put("height", it)) }
    }))

    @Test fun `고른 화질이 없으면 그 아래에서 고른다`() {
        assertEquals("720p", job("a").choose(video(360, 720, 1080))!!.label)
        assertEquals("480p", job("a").choose(video(360, 480, 1080))!!.label)
        assertEquals("1080p", job("a").choose(video(1080, 2160))!!.label)
        assertEquals("192kbps", Job("u", "n", Kind.MP3, kbps = 192).choose(video())!!.label)
        assertNull(Job("u", "n", Kind.MP4, exact = "720p 60").choose(video(720)))
    }

    @Test fun `대기열은 차례로 받고 결과를 센다`() {
        val q = Queue<String, String>()
        q.add(listOf(job("a"), job("b"), job("c")))
        assertEquals("a", q.next()!!.name)
        assertEquals(1, q.view().position); assertEquals(3, q.view().total)
        q.save("A")
        q.next(); q.fail("비공개")
        assertEquals("c", q.peek()!!.name)
        q.next(); q.save("C")
        assertNull(q.next())
        val v = q.view()
        assertTrue(v.idle); assertEquals(2, v.saved); assertEquals("b", v.failed.single().first.name); assertEquals("C", v.last)
        q.retryFailed()
        assertEquals("b", q.next()!!.name); assertEquals(3, q.view().total)
        q.save("B"); q.add(listOf(job("d")))
        assertEquals(1, q.view().total)
    }

    @Test fun `막히면 받던 것부터 이어진다`() {
        val q = Queue<String, String>()
        q.add(listOf(job("a"), job("b")))
        q.next(); q.stop("막힘")
        assertNull(q.next()); assertNull(q.peek())
        assertEquals(listOf("a", "b"), q.view().waiting.map { it.name })
        q.resume(); assertEquals("a", q.next()!!.name)
        q.cancelCurrent(); q.save("늦은 결과")
        assertEquals(0, q.view().saved)
        q.cancelAll(); assertTrue(q.view().idle)
        q.restore(listOf(job("z")), "지난번"); assertNull(q.peek()); assertEquals("지난번", q.view().stopped)
    }

    @Test fun `로딩 단계는 앞으로만 간다`() {
        val s = Steps()
        val lines = listOf(
            "[youtube] Extracting URL: https://youtu.be/abc" to Steps.Step.PAGE,
            "[youtube] abc: Downloading webpage" to Steps.Step.PAGE,
            "[youtube] abc: Downloading tv client config" to Steps.Step.PLAYER,
            "[youtube] abc: Downloading player 1234-main" to Steps.Step.PLAYER,
            "[youtube] [jsc:quickjs] Solving JS challenges using quickjs" to Steps.Step.SOLVE,
            "[youtube] abc: Downloading android vr player API JSON" to Steps.Step.SOLVE,
            "[youtube] abc: Downloading m3u8 information" to Steps.Step.FORMATS,
            "{\"id\": \"Solving JS\"}" to Steps.Step.FORMATS,
        )
        for ((line, step) in lines) { s.read(line); assertEquals(line, step, s.step) }
        assertFalse(s.read("[youtube] abc: Downloading webpage"))
        val l = Steps(); assertTrue(l.read("[youtube:tab] PLx: Downloading webpage")); assertEquals(Steps.Step.LIST, l.step)
    }

    @Test fun `진행 메시지 뒤의 JSON만 꺼낸다`() {
        assertEquals("{\"a\":1}", Command.json("[youtube] x\n[info] {y}\n{\"a\":1}\n"))
    }
}
