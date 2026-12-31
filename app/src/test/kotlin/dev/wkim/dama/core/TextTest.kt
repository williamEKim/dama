package dev.wkim.dama.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextTest {
    @Test fun `공유 문구에서 유튜브 주소를 찾는다`() {
        assertEquals("https://youtu.be/a?si=b", Links.find("이거 봐 https://example.com https://youtu.be/a?si=b 좋아"))
        assertEquals("https://music.youtube.com/watch?v=a&list=b", Links.find("https://music.youtube.com/watch?v=a&list=b"))
        assertNull(Links.find("https://evilyoutube.com/watch?v=a"))
        assertNull(Links.find("https://evil.com/youtube.com"))
        assertNull(Links.find("https://youtube.com@evil.com/a"))
        assertNull(Links.find("--exec rm"))
    }

    @Test fun `파일 이름에 쓸 수 없는 글자를 바꾼다`() {
        assertEquals("AC⧸DC： 라이브？", FileNames.safe(" AC/DC: 라이브?\n"))
        assertEquals("download", FileNames.safe(" ... "))
        assertEquals("hidden", FileNames.safe(".hidden"))
    }

    @Test fun `긴 이름은 글자를 깨지 않고 자른다`() {
        val name = FileNames.safe("가".repeat(59) + "😀😀")
        assertTrue(name.toByteArray().size <= 180)
        assertEquals("가".repeat(59), name)
    }

    @Test fun `폴더 선택기의 문서 ID를 읽는다`() {
        val music = FolderPath.of("primary:Music/담아")
        assertEquals("Music/담아", music.path)
        assertEquals("/storage/emulated/0/Music/담아/a.mp3", music.file("a.mp3"))
        assertEquals("/storage/emulated/0/a.mp3", FolderPath.of("primary:").file("a.mp3"))
        assertEquals("Documents", FolderPath.of("home:").path)
        val card = FolderPath.of("1234-5678:Music")
        assertEquals(FolderPath.Volume.SD_CARD, card.volume)
        assertNull(card.file("a.mp3"))
    }
}
