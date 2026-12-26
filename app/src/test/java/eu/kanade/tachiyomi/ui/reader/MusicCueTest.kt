package eu.kanade.tachiyomi.ui.reader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MusicCueTest {

    @Test
    fun `pages of one run share a cue`() {
        val keys = listOf("a", "a", "a")

        keys.indices.map { musicCueAt(keys, it) } shouldBe List(3) { MusicCue("a", 0) }
    }

    @Test
    fun `another key starts another cue`() {
        val keys = listOf("a", "a", "b", "b")

        musicCueAt(keys, 1) shouldBe MusicCue("a", 0)
        musicCueAt(keys, 2) shouldBe MusicCue("b", 2)
        musicCueAt(keys, 3) shouldBe MusicCue("b", 2)
    }

    @Test
    fun `a page without music has no cue`() {
        musicCueAt(listOf("a", null, "b"), 1) shouldBe null
    }

    @Test
    fun `a track reached again after other pages is a new cue`() {
        val keys = listOf("a", null, "a", "b", "a")

        musicCueAt(keys, 0) shouldBe MusicCue("a", 0)
        musicCueAt(keys, 2) shouldBe MusicCue("a", 2)
        musicCueAt(keys, 4) shouldBe MusicCue("a", 4)
    }

    @Test
    fun `a page out of range has no cue`() {
        musicCueAt(listOf("a"), 1) shouldBe null
        musicCueAt(emptyList(), 0) shouldBe null
    }

    @Test
    fun `the next track is the first other key after the page`() {
        val keys = listOf("a", "a", null, "a", "b", "c")

        nextMusicKey(keys, 0) shouldBe "b"
        nextMusicKey(keys, 2) shouldBe "a"
        nextMusicKey(keys, 4) shouldBe "c"
        nextMusicKey(keys, 5) shouldBe null
    }

    @Test
    fun `a chapter without music has no next track`() {
        nextMusicKey(listOf(null, null), 0) shouldBe null
    }
}
