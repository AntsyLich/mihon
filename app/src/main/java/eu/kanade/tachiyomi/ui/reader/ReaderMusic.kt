package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager.PreloadStatus
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import mihon.data.cache.MusicCache
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Plays the music of the page being read. A track plays once from the first page of its run, a page with another
 * track crossfades to it, and a page without music or a chapter transition fades it out.
 */
@OptIn(UnstableApi::class)
class ReaderMusic(
    private val context: Context,
    private val scope: CoroutineScope,
    private val musicCache: MusicCache,
    private val canLoadAhead: () -> Boolean,
) {

    private val _enabled = MutableStateFlow(true)

    /** Whether music plays. Turns off by itself when another app takes over the audio or headphones are unplugged. */
    val enabled = _enabled.asStateFlow()

    private var player: CrossfadePlayer? = null

    private var preloadManager: DefaultPreloadManager? = null

    private var preloadPages = emptyList<ReaderPage>()

    private var preloadKeys = emptySet<String>()

    private var source: HttpSource? = null

    // Null on a chapter transition
    private var page: ReaderPage? = null

    private var cue: ChapterCue? = null

    // Kept after the track ends, so that a run of pages plays it once
    private var playedCue: ChapterCue? = null

    private var paused = false

    private var settleJob: Job? = null

    private var lastPageChange: TimeMark? = null

    fun onPageSelected(source: HttpSource?, page: ReaderPage) {
        this.source = source
        select(page)
    }

    fun onTransitionSelected() = select(null)

    /** Fades the music out, or resumes it. A track that is over or failed starts again. */
    fun setEnabled(enabled: Boolean) {
        if (enabled == _enabled.value) return
        _enabled.value = enabled
        preloadManager?.invalidate()
        player?.setMuted(!enabled)
        if (!enabled) return
        if (player?.hasTrack != true) playedCue = null
        if (settleJob?.isActive != true) settle(after = Duration.ZERO)
    }

    fun pause() {
        paused = true
        player?.setPaused(true)
    }

    fun resume() {
        paused = false
        player?.setPaused(false)
    }

    fun release() {
        settleJob?.cancel()
        player?.release()
        preloadManager?.release()
        player = null
        preloadManager = null
    }

    private fun select(page: ReaderPage?) {
        this.page = page
        cue = page?.let {
            musicCueAt(it.chapter.musicKeys, it.index)?.let { cue -> ChapterCue(it.chapter, cue) }
        }
        // Music starts as soon as a page is read, but changes only once a page stays, so that thumbing through pages
        // doesn't load or play their tracks
        val turningQuickly = lastPageChange?.let { it.elapsedNow() < SETTLE_DELAY } == true
        lastPageChange = TimeSource.Monotonic.markNow()
        val waitForPageToStay = player?.isPlaying == true || turningQuickly
        settle(after = if (waitForPageToStay) SETTLE_DELAY else Duration.ZERO)
    }

    private fun settle(after: Duration) {
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(after)
            if (enabled.value) page?.let(::preloadNextTrack)
            playCue()
        }
    }

    private fun playCue() {
        val current = cue
        when {
            // Back on the run that is playing
            current == playedCue -> return
            current == null || !enabled.value -> {
                player?.stop()
                playedCue = null
            }
            else -> playedCue = current.takeIf { play(it) }
        }
        // The track the player let go of can load ahead again
        preloadManager?.invalidate()
    }

    private fun play(chapterCue: ChapterCue): Boolean {
        val mediaSource = chapterCue.chapter.pages?.getOrNull(chapterCue.cue.firstPage)?.let(::getMediaSource)
        if (mediaSource == null) {
            player?.stop()
            return false
        }
        (player ?: createPlayer().also { player = it }).play(mediaSource)
        return true
    }

    private fun getMediaSource(page: ReaderPage): MediaSource? {
        val musicStream = page.musicStream
        if (musicStream != null) {
            return ProgressiveMediaSource.Factory(StreamDataSource.Factory(musicStream))
                .createMediaSource(musicItem(page))
        }
        val source = source ?: return null
        return preloadManager?.getMediaSource(musicItem(page)) ?: createStreamedSource(source, page)
    }

    private fun createStreamedSource(source: HttpSource, page: ReaderPage): MediaSource {
        val dataSourceFactory = musicCache.dataSourceFactory(source, page, source.musicDataSourceFactory(page))
        val mediaSource = ProgressiveMediaSource.Factory(dataSourceFactory)
            // Loads in small steps, so that loading ahead stops after a few seconds of a track rather than a MiB
            .setContinueLoadingCheckIntervalBytes(LOAD_STEP_BYTES)
            .createMediaSource(musicItem(page))
        val listener = ParseErrorListener { scope.launch { musicCache.remove(source, page) } }
        mediaSource.addEventListener(Handler(Looper.getMainLooper()), listener)
        return mediaSource
    }

    private fun preloadNextTrack(page: ReaderPage) {
        val pages = page.chapter.pages.orEmpty()
        if (pages != preloadPages) {
            preloadPages = pages
            preloadKeys = emptySet()
            addTracksToPreload(pages)
        }
        val manager = preloadManager ?: return
        // The track about to play keeps what was loaded ahead. One that is playing would wait for itself to load.
        val startingKey = cue?.cue?.key?.takeUnless { player?.isUsing(musicItem(page).mediaId) == true }
        val wantedKeys = setOfNotNull(startingKey, nextMusicKey(page.chapter.musicKeys, page.index))
        val keys = if (wantedKeys.isNotEmpty() && canLoadAhead()) wantedKeys else emptySet()
        if (keys == preloadKeys) return
        preloadKeys = keys
        manager.setCurrentPlayingIndex(page.index)
        manager.invalidate()
    }

    private fun addTracksToPreload(pages: List<ReaderPage>) {
        preloadManager?.reset()
        val source = source ?: return
        val firstPages = pages.filter { it.musicKey != null && it.musicStream == null }.distinctBy { it.musicKey }
        if (firstPages.isEmpty()) return
        if (player == null) player = createPlayer()
        firstPages.forEach { preloadManager?.add(createStreamedSource(source, it), it.index) }
    }

    private fun targetPreloadStatus(firstPage: Int): PreloadStatus {
        val key = preloadPages.getOrNull(firstPage)?.musicKey
        return if (enabled.value && key in preloadKeys) {
            PreloadStatus.specifiedRangeLoaded(PRELOAD_DURATION.inWholeMilliseconds)
        } else {
            PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED
        }
    }

    private fun createPlayer(): CrossfadePlayer {
        val preloadManagerBuilder = DefaultPreloadManager.Builder(context, ::targetPreloadStatus)
        preloadManager = preloadManagerBuilder.build()
        return CrossfadePlayer(context, scope, preloadManagerBuilder::buildExoPlayer) { setEnabled(false) }
            .also { it.setPaused(paused) }
    }

    private val ReaderChapter.musicKeys get() = pages.orEmpty().map { it.musicKey }

    private data class ChapterCue(val chapter: ReaderChapter, val cue: MusicCue)
}

private val SETTLE_DELAY = 1.seconds

private val PRELOAD_DURATION = 5.seconds

private const val LOAD_STEP_BYTES = 64 * 1024
