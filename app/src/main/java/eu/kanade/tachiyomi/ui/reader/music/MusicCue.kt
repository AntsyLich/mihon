package eu.kanade.tachiyomi.ui.reader.music

/**
 * The track [url] as played from the run of consecutive pages that starts at [firstPage].
 */
data class MusicCue(val url: String, val firstPage: Int)

/**
 * The cue of the page at [index] of a chapter whose pages play [musicUrls], or null when that page has no music.
 */
fun musicCueAt(musicUrls: List<String?>, index: Int): MusicCue? {
    val url = musicUrls.getOrNull(index) ?: return null
    var firstPage = index
    while (firstPage > 0 && musicUrls[firstPage - 1] == url) firstPage--
    return MusicCue(url, firstPage)
}
