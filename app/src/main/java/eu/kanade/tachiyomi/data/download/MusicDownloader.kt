package eu.kanade.tachiyomi.data.download

import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccessCancellingBody
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.storage.saveTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import logcat.LogPriority
import mihon.data.cache.MusicCache
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.CacheControl
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.comicInfoMusic
import tachiyomi.core.metadata.comicinfo.musicTrackFiles
import tachiyomi.core.metadata.comicinfo.parseComicInfo
import java.util.Locale

/**
 * Saves the music of downloaded chapters next to their pages, in the files their ComicInfo.xml names.
 *
 * The ComicInfo.xml is written before the first track, so every saved track is listed in it, and a later try deletes
 * them before the page count is checked.
 */
@Inject
@SingleIn(AppScope::class)
class MusicDownloader(
    private val xml: XML,
    private val musicCache: MusicCache,
) {

    /**
     * Deletes the tracks the ComicInfo.xml of an earlier try in [tmpDir] lists, or that file when it can't be read.
     */
    fun deleteEarlierTracks(tmpDir: UniFile) {
        val comicInfoFile = tmpDir.findFile(COMIC_INFO_FILE) ?: return
        val comicInfo = try {
            comicInfoFile.openInputStream().use(xml::parseComicInfo)
        } catch (e: Exception) {
            // Being stopped while writing it leaves it cut short, before any track was saved
            logcat(LogPriority.WARN, e) { "Failed to read $COMIC_INFO_FILE of an earlier try" }
            comicInfoFile.delete()
            return
        }
        comicInfo.musicTrackFiles().values.forEach { filename ->
            tmpDir.findFile(filename)?.delete()
            tmpDir.findFile("$filename.tmp")?.delete()
        }
    }

    /**
     * The music of [pages] to list in the chapter's ComicInfo.xml, naming the file each track is saved in.
     */
    fun comicInfoMusic(pages: List<Page>): ComicInfo.Music? {
        val musicUrls = pages.map { it.musicUrl }
        val trackUrls = musicUrls.filterNotNull().distinct()
        val digitCount = trackUrls.size.toString().length.coerceAtLeast(3)
        val trackFiles = trackUrls.withIndex().associate { (index, url) ->
            url to "music_%0${digitCount}d".format(Locale.ENGLISH, index + 1)
        }
        return comicInfoMusic(musicUrls, trackFiles)
    }

    /**
     * Saves the tracks [music] lists in [tmpDir]. A track that fails is left out, to stream when its pages are read.
     */
    suspend fun download(music: ComicInfo.Music?, source: HttpSource, tmpDir: UniFile) {
        music?.tracks.orEmpty().forEach { track ->
            val url = track.url ?: return@forEach
            val filename = track.file ?: return@forEach
            try {
                copyTrackFromCache(url, tmpDir, filename) ?: downloadTrack(url, source, tmpDir, filename)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // A cancelled track call fails its read with an IOException
                currentCoroutineContext().ensureActive()
                logcat(LogPriority.WARN, e) { "Failed to download music $url" }
                tmpDir.findFile("$filename.tmp")?.delete()
            }
        }
    }

    private fun copyTrackFromCache(url: String, tmpDir: UniFile, filename: String): UniFile? {
        val file = musicCache.openTrack(url)?.use { input ->
            tmpDir.findFile("$filename.tmp")?.delete()
            tmpDir.createFile("$filename.tmp")!!.also { file ->
                file.openOutputStream().use { input.copyTo(it) }
            }
        } ?: return null
        file.renameTo(filename)
        return file
    }

    private suspend fun downloadTrack(url: String, source: HttpSource, tmpDir: UniFile, filename: String): UniFile {
        return flow {
            tmpDir.findFile("$filename.tmp")?.delete()
            val file = tmpDir.createFile("$filename.tmp")!!
            // Tracks are megabytes, which would push the source's other responses out of its small HTTP cache
            val request = GET(url, source.headers, CacheControl.Builder().noStore().build())
            source.client.newCall(request).awaitSuccessCancellingBody().use {
                it.body.source().saveTo(file.openOutputStream())
            }
            file.renameTo(filename)
            emit(file)
        }
            .retryDownload()
            .first()
    }
}
