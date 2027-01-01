package dev.wkim.dama.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VideoTest {
    private fun format(id: String, vararg values: Pair<String, Any>) =
        JSONObject().put("format_id", id).put("vcodec", "none").put("acodec", "none").put("protocol", "https")
            .also { for ((k, v) in values) it.put(k, v) }

    private fun picture(id: String, w: Int, h: Int, codec: String, size: Long, vararg more: Pair<String, Any>) =
        format(id, "width" to w, "height" to h, "vcodec" to codec, "filesize" to size, "fps" to 30, *more)

    private val formats = listOf(
        format("sb0", "width" to 160, "height" to 90),
        format("140-drc", "acodec" to "mp4a.40.2", "ext" to "m4a", "abr" to 129.5, "filesize" to 1000),
        format("140", "acodec" to "mp4a.40.2", "ext" to "m4a", "abr" to 129.5, "filesize" to 1100),
        format("251", "acodec" to "opus", "ext" to "webm", "abr" to 135.2, "filesize" to 1200),
        format("18", "width" to 640, "height" to 360, "vcodec" to "avc1.42001E", "acodec" to "mp4a.40.2", "filesize" to 900),
        picture("134", 640, 360, "avc1.4d401e", 5000),
        picture("248", 1920, 1080, "vp9", 9000),
        picture("270", 1920, 1080, "avc1.640028", 8800, "protocol" to "m3u8_native"),
        picture("299", 1920, 1080, "avc1.64002a", 9900, "fps" to 60),
        picture("337", 3840, 2160, "vp09.02.51.10", 80000, "dynamic_range" to "HDR10"),
        picture("313", 3840, 2160, "vp9", 70000),
        picture("drm", 7680, 4320, "av01.0", 1, "has_drm" to true),
    )

    private fun video(list: List<JSONObject> = formats, edit: JSONObject.() -> Unit = {}) = Video(
        "https://youtu.be/abc",
        JSONObject().put("title", "제목").put("channel", "가수 - Topic").put("duration", 200)
            .put("artist", JSONObject.NULL)
            .put("formats", JSONArray().also { a -> list.forEach { a.put(it) } }).apply(edit),
    )

    @Test fun `화질마다 재생이 잘 되는 형식을 고른다`() {
        val v = video().video
        assertEquals(listOf("2160p", "1080p 60", "360p"), v.map { it.label })
        assertEquals(listOf("313+140", "299+140", "134+140"), v.map { it.format })
        assertEquals(listOf("VP9", "H.264", "H.264"), v.map { it.detail })
        assertEquals(9900L + 1100, v[1].resultBytes)
    }

    @Test fun `mp3 크기는 음질과 길이로 계산한다`() {
        val a = video().audio
        assertEquals(listOf(320, 256, 192, 128), a.map { it.kbps })
        assertEquals("251", a[0].format)
        assertEquals(1200L, a[0].downloadBytes)
        assertEquals(192 * 125L * 200, a[2].resultBytes)
        assertEquals(135, video().sourceKbps)
    }

    @Test fun `세로 영상은 짧은 변으로 부른다`() {
        val v = video(listOf(formats[2], picture("137", 1080, 1920, "avc1", 10))).video
        assertEquals("1080p", v.single().label)
    }

    @Test fun `소리가 없는 영상도 mp4 목록이 비지 않게 합본을 쓴다`() {
        val v = video(listOf(formats[4]))
        assertEquals("18", v.video.single().format)
        assertEquals("18", v.audio.first().format)
        assertNull(v.sourceKbps)
    }

    @Test fun `크기가 없으면 비트레이트로 추정하고 그것도 없으면 비운다`() {
        val sound = format("140", "acodec" to "mp4a", "ext" to "m4a", "tbr" to 128.0)
        val v = video(listOf(sound, format("1", "vcodec" to "avc1", "height" to 720, "tbr" to 1000.0)))
        assertEquals((1000 + 128) * 125L * 200, v.video.single().resultBytes)
        assertNull(video(listOf(sound, format("1", "vcodec" to "avc1", "height" to 720))).video.single().resultBytes)
    }

    @Test fun `아티스트 기본값`() {
        assertEquals("가수", video().artist)
        assertEquals("A, B", video { put("artists", JSONArray().put("A").put("B")) }.artist)
    }

    @Test fun `표지는 큰 jpg를 먼저 시도한다`() {
        fun t(u: String) = JSONObject().put("url", u)
        val v = video {
            put("thumbnails", JSONArray().put(t("https://i/s.jpg?a=1")).put(t("https://i/b.jpg")).put(t("https://i/b.webp")))
        }
        assertEquals(listOf("https://i/b.jpg", "https://i/s.jpg?a=1", "https://i/b.webp"), v.covers)
    }

    @Test fun `고친 제목과 아티스트를 그대로 넣는다`() {
        val v = video { put("webpage_url", "https://x") }
        val out = JSONObject(v.edited("100% \"새\" 제목", "", "https://i/b.jpg"))
        assertEquals("100% \"새\" 제목", out.getString("meta_title"))
        assertEquals("", out.getString("meta_artist"))
        assertFalse(out.has("webpage_url"))
        assertEquals("https://i/b.jpg", out.getJSONArray("thumbnails").getJSONObject(0).getString("url"))
        assertEquals(0, JSONObject(v.edited("a", "b", null)).getJSONArray("thumbnails").length())
    }

    @Test fun `받을 수 없는 것은 이유를 알린다`() {
        fun problem(run: () -> Unit): Problem {
            try { run() } catch (e: VideoException) { return e.problem }
            fail("예외가 나야 한다"); throw AssertionError()
        }
        assertEquals(Problem.NOT_FOUND, problem { video { put("_type", "playlist") } })
        assertEquals(Problem.LIVE, problem { video { put("live_status", "is_live") } })
        assertEquals(Problem.NO_FORMATS, problem { video(emptyList()) })
    }

    @Test fun `진행률은 영상과 음성을 합쳐 뒤로 가지 않는다`() {
        val p = Progress(1000)
        fun line(now: Int, total: Int) = "DAMA|$now|$total|NA|2048.5"
        assertFalse(p.read("[youtube] abc"))
        assertTrue(p.read(line(400, 800)))
        assertEquals(40, p.percent)
        assertEquals(2048L, p.speed)
        p.read(line(800, 800)); assertEquals(80, p.percent)
        p.read(line(100, 200)); assertEquals(90, p.percent)
        p.read(line(200, 200)); assertEquals(99, p.percent)
        assertTrue(p.read("[Merger] Merging formats"))
        assertTrue(p.converting)
        assertNull(p.percent)
        assertFalse(p.read("[Metadata] Adding"))

        val unknown = Progress(null)
        unknown.read("DAMA|50|NA|200.0|NA"); assertEquals(25, unknown.percent)
        unknown.read("DAMA|50|NA|NA|NA"); assertNull(unknown.percent)
    }
}
