package eu.kanade.tachiyomi.ui.reader

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSourceEventListener
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import okhttp3.Call
import okhttp3.Callback
import java.io.IOException

// Never requested, as only the request the source builds has the track's url
private const val STAND_IN_URL = "https://music.invalid/"

/** The track of [page], whose media id is the same on every page that plays it. */
fun musicItem(page: ReaderPage): MediaItem {
    // Downloaded archives name their tracks the same in every chapter
    val mediaId = if (page.musicStream != null) "${page.chapter.chapter.id}/${page.musicKey}" else page.musicKey!!
    return MediaItem.Builder().setMediaId(mediaId).setUri(STAND_IN_URL).build()
}

@OptIn(UnstableApi::class)
fun HttpSource.musicDataSourceFactory(page: Page): DataSource.Factory =
    OkHttpDataSource.Factory(musicCallFactory(page))

/**
 * Asks the source for the request of the track of [page] each time it's fetched, as its url may be short-lived, and
 * sends it as the source built it, with only the headers the player needs added.
 */
internal fun HttpSource.musicCallFactory(page: Page): Call.Factory {
    // Tracks are megabytes, which would push the source's other responses out of its small HTTP cache
    val cachelessClient = client.newBuilder().cache(null).build()
    return Call.Factory { playerRequest ->
        MusicCall(cachelessClient.newCall(playerRequest)) {
            val musicRequest = getMusicRequest(page)
            val headers = musicRequest.headers.newBuilder()
                .apply { playerRequest.headers.forEach { (name, value) -> set(name, value) } }
                .build()
            cachelessClient.newCall(musicRequest.newBuilder().headers(headers).build())
        }
    }
}

/** Tells when a response turns out not to be a track, such as an error page sent as a success. */
@OptIn(UnstableApi::class)
internal class ParseErrorListener(private val onParseError: () -> Unit) : MediaSourceEventListener {

    override fun onLoadError(
        windowIndex: Int,
        mediaPeriodId: MediaSource.MediaPeriodId?,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        error: IOException,
        wasCanceled: Boolean,
    ) {
        if (error is ParserException) onParseError()
    }
}

/** Enqueues the call [createCall] suspends to build, in place of the [playerCall] that is never sent. */
private class MusicCall(
    private val playerCall: Call,
    private val createCall: suspend () -> Call,
) : Call by playerCall {

    private val scope = CoroutineScope(Dispatchers.IO)

    @Volatile
    private var musicCall: Call? = null

    override fun enqueue(responseCallback: Callback) {
        val creation = scope.async { createCall().also { musicCall = it } }
        creation.invokeOnCompletion { error ->
            if (error == null) {
                creation.getCompleted().enqueue(responseCallback)
            } else {
                responseCallback.onFailure(this, error as? IOException ?: IOException(error))
            }
        }
    }

    override fun cancel() {
        playerCall.cancel()
        scope.cancel()
        musicCall?.cancel()
    }
}
