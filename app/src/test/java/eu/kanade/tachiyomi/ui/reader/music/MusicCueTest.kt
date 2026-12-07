package eu.kanade.tachiyomi.ui.reader.music

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MusicCueTest {

    @Test
    fun `pages of one run share a cue`() {
        val urls = listOf("a", "a", "a")

        urls.indices.map { musicCueAt(urls, it) } shouldBe List(3) { MusicCue("a", 0) }
    }

    @Test
    fun `another url starts another cue`() {
        val urls = listOf("a", "a", "b", "b")

        musicCueAt(urls, 1) shouldBe MusicCue("a", 0)
        musicCueAt(urls, 2) shouldBe MusicCue("b", 2)
        musicCueAt(urls, 3) shouldBe MusicCue("b", 2)
    }

    @Test
    fun `a page without music has no cue`() {
        musicCueAt(listOf("a", null, "b"), 1) shouldBe null
    }

    @Test
    fun `a track reached again after other pages is a new cue`() {
        val urls = listOf("a", null, "a", "b", "a")

        musicCueAt(urls, 0) shouldBe MusicCue("a", 0)
        musicCueAt(urls, 2) shouldBe MusicCue("a", 2)
        musicCueAt(urls, 4) shouldBe MusicCue("a", 4)
    }

    @Test
    fun `a page out of range has no cue`() {
        musicCueAt(listOf("a"), 1) shouldBe null
        musicCueAt(emptyList(), 0) shouldBe null
    }

    @Test
    fun `the next track is the first other url after the page`() {
        val urls = listOf("a", "a", null, "a", "b", "c")

        nextMusicUrl(urls, 0) shouldBe "b"
        nextMusicUrl(urls, 2) shouldBe "a"
        nextMusicUrl(urls, 4) shouldBe "c"
        nextMusicUrl(urls, 5) shouldBe null
    }

    @Test
    fun `a chapter without music has no next track`() {
        nextMusicUrl(listOf(null, null), 0) shouldBe null
    }
}
