package eu.kanade.tachiyomi.ui.reader

/** The track [key] as played from the run of consecutive pages that starts at [firstPage]. */
data class MusicCue(val key: String, val firstPage: Int)

/** The cue of the page at [index] of a chapter whose pages play [musicKeys], or null when that page has no music. */
fun musicCueAt(musicKeys: List<String?>, index: Int): MusicCue? {
    val key = musicKeys.getOrNull(index) ?: return null
    var firstPage = index
    while (firstPage > 0 && musicKeys[firstPage - 1] == key) firstPage--
    return MusicCue(key, firstPage)
}

/** The next track after the one of the page at [index], to load ahead, or null when the chapter has none. */
fun nextMusicKey(musicKeys: List<String?>, index: Int): String? {
    val key = musicKeys.getOrNull(index)
    return musicKeys.drop(index + 1).firstOrNull { it != null && it != key }
}
