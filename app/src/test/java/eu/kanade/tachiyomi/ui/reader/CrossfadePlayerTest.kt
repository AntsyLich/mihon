package eu.kanade.tachiyomi.ui.reader

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioBecomingNoisyManager
import androidx.media3.common.audio.AudioFocusManager
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class CrossfadePlayerTest {

    /** What each player was given to play, with null where it was cleared. */
    private val loaded: List<List<String?>> get() = sources

    private val sources = mutableListOf<MutableList<String?>>()

    private val scheduler = TestCoroutineScheduler()

    private lateinit var player: CrossfadePlayer

    @BeforeEach
    fun setUp() {
        mockkStatic(Looper::class)
        every { Looper.getMainLooper() } returns mockk()
        mockkConstructor(AudioFocusManager::class, AudioBecomingNoisyManager::class)
        every { anyConstructed<AudioFocusManager>().setAudioAttributes(any()) } returns Unit
        every { anyConstructed<AudioFocusManager>().updateAudioFocus(any(), any()) } returns
            AudioFocusManager.PLAYER_COMMAND_PLAY_WHEN_READY
        every { anyConstructed<AudioBecomingNoisyManager>().setEnabled(any()) } returns Unit
        val scope = CoroutineScope(StandardTestDispatcher(scheduler))
        player = CrossfadePlayer(mockk(relaxed = true), scope, { fakePlayer() }, onInterrupted = {})
    }

    @AfterEach
    fun tearDown() = unmockkAll()

    @Test
    fun `another track is loaded next to the one playing`() {
        play("a")
        fadeIn()
        play("b")

        loaded shouldBe listOf(listOf("a"), listOf("b"))
    }

    @Test
    fun `the track that is playing plays on`() {
        play("a")
        fadeIn()
        play("a")

        loaded shouldBe listOf(listOf("a"), emptyList())
        player.hasTrack shouldBe true
    }

    @Test
    fun `a track that is fading out comes back`() {
        play("a")
        fadeIn()
        player.stop()
        player.hasTrack shouldBe false
        play("a")

        loaded shouldBe listOf(listOf("a"), emptyList())
        player.hasTrack shouldBe true
    }

    @Test
    fun `going back during a crossfade returns to the first track`() {
        play("a")
        fadeIn()
        play("b")
        play("a")

        loaded shouldBe listOf(listOf("a"), listOf("b", null))
        player.hasTrack shouldBe true
    }

    private fun play(mediaId: String) {
        val item = MediaItem.Builder().setMediaId(mediaId).build()
        player.play(mockk<MediaSource> { every { mediaItem } returns item })
    }

    /** Makes the track audible, as a silent one is dropped when it goes out. */
    private fun fadeIn() = scheduler.advanceTimeBy(100)

    /** Plays as soon as it's asked to. */
    private fun fakePlayer(): ExoPlayer {
        val played = mutableListOf<String?>().also(sources::add)
        lateinit var listener: Player.Listener
        var volume = 0f
        var playing = false
        return mockk(relaxed = true) {
            every { addListener(any()) } answers { listener = firstArg() }
            every { this@mockk.volume } answers { volume }
            every { this@mockk.volume = any() } answers { volume = firstArg() }
            every { setMediaSource(any()) } answers {
                played += firstArg<MediaSource>().mediaItem.mediaId
            }
            every { clearMediaItems() } answers { played += null }
            every { playbackState } returns Player.STATE_READY
            every { isPlaying } answers { playing }
            every { playWhenReady = any() } answers {
                val play = firstArg<Boolean>()
                if (play != playing) {
                    playing = play
                    listener.onIsPlayingChanged(play)
                }
            }
        }
    }
}
