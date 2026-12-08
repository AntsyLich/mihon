package tachiyomi.core.metadata.comicinfo

/**
 * The music of a chapter whose pages play [musicUrls], naming the file each track in [trackFiles] is saved in, or
 * null when no page has music.
 */
fun comicInfoMusic(musicUrls: List<String?>, trackFiles: Map<String, String>): ComicInfo.Music? {
    val tracks = musicUrls.withIndex()
        .mapNotNull { (index, url) -> url?.let { it to index } }
        .groupBy({ it.first }, { it.second })
        .map { (url, pages) -> ComicInfo.Track(url, trackFiles[url], pages.joinToString(",")) }
    return tracks.ifEmpty { null }?.let { ComicInfo.Music(it) }
}

val ComicInfo.hasMusic: Boolean
    get() = musicUrls().isNotEmpty()

/**
 * The music URL of each page with music, by its index.
 */
fun ComicInfo.musicUrls(): Map<Int, String> = music?.tracks.orEmpty()
    .flatMap { track ->
        val pages = track.pages.orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }
        track.url?.let { url -> pages.map { it to url } }.orEmpty()
    }
    .toMap()

/**
 * The file each track saved with the chapter is in, by its URL.
 */
fun ComicInfo.musicTrackFiles(): Map<String, String> = music?.tracks.orEmpty()
    .mapNotNull { track -> track.url?.let { url -> track.file?.let { url to it } } }
    .toMap()
