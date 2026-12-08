package eu.kanade.tachiyomi.ui.reader.music

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager.PreloadStatus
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
import mihon.data.cache.MusicCache
import okhttp3.CacheControl
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Plays the music of the page being read. A track plays once from the first page of its run, a page with another
 * track crossfades to it and a page without music fades it out.
 *
 * @param onInterrupted called when losing audio focus or unplugging headphones muted the music, which stays muted
 * until [setMuted] lifts it.
 */
@OptIn(UnstableApi::class)
@AssistedInject
class ReaderMusic(
    @Assisted private val scope: CoroutineScope,
    @Assisted private val getSource: () -> HttpSource?,
    @Assisted private val canLoadAhead: () -> Boolean,
    @Assisted private val onInterrupted: () -> Unit,
    private val context: Context,
    private val musicCache: MusicCache,
) {

    @AssistedFactory
    fun interface Factory {
        fun create(
            @Assisted scope: CoroutineScope,
            @Assisted getSource: () -> HttpSource?,
            @Assisted canLoadAhead: () -> Boolean,
            @Assisted onInterrupted: () -> Unit,
        ): ReaderMusic
    }

    private var player: CrossfadePlayer? = null

    private var preloadManager: DefaultPreloadManager? = null

    /**
     * The music of the chapter whose tracks the preload manager holds, by page.
     */
    private var preloadMusicUrls = emptyList<String?>()

    /**
     * The tracks to load ahead: the next one, and the one about to play so that it keeps what was loaded ahead.
     */
    private var preloadUrls = emptySet<String>()

    private var page: ReaderPage? = null

    private var cue: ChapterCue? = null

    /**
     * The cue whose track was started, kept after the track ends so that a run of pages plays it once.
     */
    private var playedCue: ChapterCue? = null

    private var muted = false

    private var inBackground = false

    private var settleJob: Job? = null

    private var lastPageChange: TimeMark? = null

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
        cue = musicCueAt(musicUrls, page.index)?.let { ChapterCue(page.chapter, it) }
        // Music starts as soon as a page is read, but changes only once a page stays, so that thumbing through pages
        // doesn't load or play their tracks
        val turningQuickly = lastPageChange?.let { it.elapsedNow() < SETTLE_DELAY } == true
        lastPageChange = TimeSource.Monotonic.markNow()
        val waitForPageToStay = player?.isPlaying == true || turningQuickly
        settle(after = if (waitForPageToStay) SETTLE_DELAY else Duration.ZERO)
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
     * Fades the music out while [muted]. Lifting it resumes the track, or starts the one reached in the meantime.
     */
    fun setMuted(muted: Boolean) {
        if (muted == this.muted) return
        this.muted = muted
        preloadManager?.invalidate()
        player?.setMuted(muted)
        if (!muted && cue != playedCue && settleJob?.isActive != true) settle(after = Duration.ZERO)
    }

    fun pause() {
        inBackground = true
        player?.setPaused(true)
    }

    fun resume() {
        inBackground = false
        player?.setPaused(false)
    }

    fun release() {
        settleJob?.cancel()
        player?.release()
        preloadManager?.release()
        player = null
        preloadManager = null
        preloadMusicUrls = emptyList()
    }

    /**
     * Stops the music. The next page starts its track from the start, even if it's the same one.
     */
    private fun stop() {
        settleJob?.cancel()
        cue = null
        playedCue = null
        player?.stop()
        preloadUrls = emptySet()
        preloadManager?.invalidate()
    }

    /**
     * [after] that long on the same page, loads ahead for it and plays its track.
     */
    private fun settle(after: Duration) {
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(after)
            val settledPage = page ?: return@launch
            val musicUrls = settledPage.chapter.pages.orEmpty().map { it.musicUrl }
            preloadNextTrack(settledPage.chapter, musicUrls, settledPage.index)
            playCue()
        }
    }

    private fun playCue() {
        val current = cue
        when {
            // Back on the run that is playing
            current == playedCue -> return
            current == null || muted -> {
                player?.stop()
                playedCue = null
            }
            else -> playedCue = current.takeIf { play(it) }
        }
        // The track the player let go of can load ahead again
        preloadManager?.invalidate()
    }

    /**
     * Crossfades to the track of [chapterCue] from its start, returning whether it started. The current track fades
     * out either way.
     */
    private fun play(chapterCue: ChapterCue): Boolean {
        val url = chapterCue.cue.url
        val mediaSource = chapterCue.chapter.pageLoader?.music?.getMusicSource(url) ?: streamTrack(url)
        if (mediaSource == null) {
            player?.stop()
            return false
        }
        (player ?: createPlayer().also { player = it }).play(mediaSource)
        return true
    }

    private fun streamTrack(url: String): MediaSource? {
        val mediaItem = MediaItem.fromUri(url)
        // The preloaded source is still taken while the same track fades out
        val preloaded = preloadManager?.getMediaSource(mediaItem)?.takeUnless { player?.isUsing(it) == true }
        return preloaded ?: streamFactory()?.createMediaSource(mediaItem)
    }

    private fun streamFactory(): MediaSource.Factory? = getSource()?.let {
        ProgressiveMediaSource.Factory(musicCache.dataSourceFactory(it.musicDataSourceFactory()))
            // Loads in small steps, so that loading ahead stops after a few seconds of a track rather than a MiB
            .setContinueLoadingCheckIntervalBytes(LOAD_STEP_BYTES)
    }

    /**
     * Has the preload manager load the start of the next track after the page at [index] while this one plays.
     */
    private fun preloadNextTrack(chapter: ReaderChapter, musicUrls: List<String?>, index: Int) {
        if (musicUrls != preloadMusicUrls) {
            preloadMusicUrls = musicUrls
            preloadUrls = emptySet()
            addTracksToPreload(chapter, musicUrls)
        }
        val manager = preloadManager ?: return
        val wantedUrls = setOfNotNull(cue?.cue?.url, nextMusicUrl(musicUrls, index))
        val urls = if (wantedUrls.isNotEmpty() && canLoadAhead()) wantedUrls else emptySet()
        if (urls == preloadUrls) return
        preloadUrls = urls
        manager.setCurrentPlayingIndex(index)
        manager.invalidate()
    }

    /**
     * Gives the preload manager the tracks of [chapter] that stream, ranked by their first page, replacing the last
     * chapter's.
     */
    private fun addTracksToPreload(chapter: ReaderChapter, musicUrls: List<String?>) {
        preloadManager?.reset()
        val savedMusic = chapter.pageLoader?.music
        val urls = musicUrls.filterNotNull().distinct().filter { savedMusic?.getMusicSource(it) == null }
        if (urls.isEmpty()) return
        val factory = streamFactory() ?: return
        if (player == null) player = createPlayer()
        urls.forEach { preloadManager?.add(factory.createMediaSource(MediaItem.fromUri(it)), musicUrls.indexOf(it)) }
    }

    private fun targetPreloadStatus(firstPage: Int): PreloadStatus {
        val url = preloadMusicUrls.getOrNull(firstPage)
        return if (!muted && url in preloadUrls) {
            PreloadStatus.specifiedRangeLoaded(PRELOAD_DURATION.inWholeMilliseconds)
        } else {
            PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED
        }
    }

    private fun createPlayer(): CrossfadePlayer {
        val preloadManagerBuilder = DefaultPreloadManager.Builder(context, ::targetPreloadStatus)
        preloadManager = preloadManagerBuilder.build()
        return CrossfadePlayer(context, scope, preloadManagerBuilder::buildExoPlayer, onInterrupted).also {
            it.setMuted(muted)
            it.setPaused(inBackground)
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

private val SETTLE_DELAY = 1.seconds

private val PRELOAD_DURATION = 5.seconds

private const val LOAD_STEP_BYTES = 64 * 1024
