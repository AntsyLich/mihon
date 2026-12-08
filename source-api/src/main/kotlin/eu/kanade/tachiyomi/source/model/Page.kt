package eu.kanade.tachiyomi.source.model

import android.net.Uri
import eu.kanade.tachiyomi.network.ProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
open class Page(
    val index: Int,
    val url: String = "",
    var imageUrl: String? = null,
    /**
     * URL of the music that plays while this page is shown, or `null` for none.
     *
     * Consecutive pages with the same URL are one track, played once from its start without looping. A page with
     * another URL switches to that track. Requested with a GET through the source's client and headers, which may
     * add a `Range` header.
     *
     * @since tachiyomix 1.7
     */
    var musicUrl: String? = null,
) : ProgressListener {

    @Transient
    var uri: Uri? = null // Deprecated but can't be deleted due to extensions

    // Called by extensions built against tachiyomix 1.6 and older
    @Deprecated("Use the constructor without uri", level = DeprecationLevel.HIDDEN)
    constructor(index: Int, url: String = "", imageUrl: String? = null, uri: Uri? = null) : this(index, url, imageUrl) {
        this.uri = uri
    }

    val number: Int
        get() = index + 1

    @Transient
    private val _statusFlow = MutableStateFlow<State>(State.Queue)

    @Transient
    val statusFlow = _statusFlow.asStateFlow()
    var status: State
        get() = _statusFlow.value
        set(value) {
            _statusFlow.value = value
        }

    @Transient
    private val _progressFlow = MutableStateFlow(0)

    @Transient
    val progressFlow = _progressFlow.asStateFlow()
    var progress: Int
        get() = _progressFlow.value
        set(value) {
            _progressFlow.value = value
        }

    override fun update(bytesRead: Long, contentLength: Long, done: Boolean) {
        progress = if (contentLength > 0) {
            (100 * bytesRead / contentLength).toInt()
        } else {
            -1
        }
    }

    sealed interface State {
        data object Queue : State
        data object LoadPage : State
        data object DownloadImage : State
        data object Ready : State
        data class Error(val error: Throwable) : State
    }
}
