package eu.kanade.tachiyomi.ui.reader.music

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import logcat.LogPriority
import okhttp3.CacheControl
import tachiyomi.core.common.util.system.logcat
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Plays the music of the page being read. A track plays once from the first page of its run, a page with another
 * track switches to it and a page without music stops it.
 *
 * @param onInterrupted called when losing audio focus or unplugging headphones paused the music, which stays paused
 * until [setMuted] lifts it.
 */
@OptIn(UnstableApi::class)
@AssistedInject
class ReaderMusic(
    @Assisted private val scope: CoroutineScope,
    @Assisted private val getSource: () -> HttpSource?,
    @Assisted private val onInterrupted: () -> Unit,
    private val context: Context,
) {

    @AssistedFactory
    fun interface Factory {
        fun create(
            @Assisted scope: CoroutineScope,
            @Assisted getSource: () -> HttpSource?,
            @Assisted onInterrupted: () -> Unit,
        ): ReaderMusic
    }

    private var player: ExoPlayer? = null

    private var page: ReaderPage? = null

    private var cue: ChapterCue? = null

    /**
     * The cue whose track was started, kept after the track ends so that a run of pages plays it once.
     */
    private var playedCue: ChapterCue? = null

    private var muted = false

    private var inBackground = false

    private var cueJob: Job? = null

    /**
     * Follows the reader to [page], playing its music when [enabled]. Returns whether there's music to control.
     */
    fun onPageChanged(page: ReaderPage, enabled: Boolean): Boolean {
        this.page = page
        if (!enabled) {
            stop()
            return false
        }
        val musicUrls = page.chapter.pages.orEmpty().map { it.musicUrl }
        val newCue = musicCueAt(musicUrls, page.index)
            ?.let { ChapterCue(page.chapter, it) }
        if (newCue != cue) {
            cue = newCue
            // A track starts only once its page stays, so that flinging past it doesn't sound it
            startCue(SETTLE_DELAY)
        }
        return musicUrls.any { it != null }
    }

    /**
     * Applies the setting turned on or off while on the last page, returning whether there's music to control.
     */
    fun onEnabledChanged(enabled: Boolean): Boolean {
        val page = page ?: return false
        return onPageChanged(page, enabled)
    }

    /**
     * Pauses the music while [muted]. Lifting it resumes the track, or starts the one reached in the meantime.
     */
    fun setMuted(muted: Boolean) {
        if (muted == this.muted) return
        this.muted = muted
        when {
            muted || cue == playedCue -> updatePlayWhenReady()
            cueJob?.isActive != true -> startCue(Duration.ZERO)
        }
    }

    fun pause() {
        inBackground = true
        updatePlayWhenReady()
    }

    fun resume() {
        inBackground = false
        updatePlayWhenReady()
    }

    fun release() {
        cueJob?.cancel()
        player?.release()
        player = null
    }

    /**
     * Stops at once. The next page starts its track from the start, even if it's the same one.
     */
    private fun stop() {
        cueJob?.cancel()
        cue = null
        playedCue = null
        stopTrack()
    }

    private fun startCue(delay: Duration) {
        cueJob?.cancel()
        cueJob = scope.launch {
            delay(delay)
            val current = cue
            when {
                // Back on the run that is playing before it settled elsewhere
                current == playedCue -> return@launch
                current == null || muted -> {
                    stopTrack()
                    playedCue = null
                }
                else -> playedCue = current.takeIf { play(it) }
            }
        }
    }

    /**
     * Plays the track of [chapterCue] from its start in place of the current one, returning whether it started. The
     * current track stops either way.
     */
    private fun play(chapterCue: ChapterCue): Boolean {
        val source = getSource()
        if (source == null) {
            stopTrack()
            return false
        }
        val mediaSource = ProgressiveMediaSource.Factory(source.musicDataSourceFactory())
            .createMediaSource(MediaItem.fromUri(chapterCue.cue.url))
        val exoPlayer = player ?: createPlayer().also { player = it }
        exoPlayer.setMediaSource(mediaSource)
        exoPlayer.prepare()
        updatePlayWhenReady()
        return true
    }

    private fun stopTrack() {
        player?.stop()
        player?.clearMediaItems()
    }

    private fun updatePlayWhenReady() {
        player?.playWhenReady = !muted && !inBackground
    }

    private fun createPlayer(): ExoPlayer {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        return ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply { addListener(PlayerListener()) }
    }

    private inner class PlayerListener : Player.Listener {

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Also gives up audio focus, which an ended track would otherwise keep
            if (playbackState == Player.STATE_ENDED) player?.stop()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val interrupted = reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
            if (!playWhenReady && interrupted) onInterrupted()
        }

        override fun onPlayerError(error: PlaybackException) {
            logcat(LogPriority.WARN, error) { "Failed to play music ${playedCue?.cue?.url}" }
        }
    }

    private data class ChapterCue(val chapter: ReaderChapter, val cue: MusicCue)
}

/**
 * Requests tracks like page images, through the source's client with all of its headers.
 */
@OptIn(UnstableApi::class)
private fun HttpSource.musicDataSourceFactory(): DataSource.Factory =
    OkHttpDataSource.Factory { request ->
        // Set one by one, as a map would drop the source's repeated header names
        val headers = headers.newBuilder()
            .apply { request.headers.forEach { (name, value) -> set(name, value) } }
            .build()
        client.newCall(request.newBuilder().headers(headers).build())
    }
        // Tracks are megabytes, which would push the source's other responses out of its small HTTP cache
        .setCacheControl(CacheControl.Builder().noStore().build())

private val SETTLE_DELAY = 250.milliseconds
