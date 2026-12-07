package eu.kanade.tachiyomi.ui.reader.music

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import logcat.LogPriority
import mihon.core.archive.ArchiveReader
import mihon.core.archive.archiveReader
import nl.adaptivity.xmlutil.serialization.XML
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.hasMusic
import tachiyomi.core.metadata.comicinfo.musicTrackFiles
import tachiyomi.core.metadata.comicinfo.musicUrls
import tachiyomi.core.metadata.comicinfo.parseComicInfo
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * The music a chapter on disk lists in its ComicInfo.xml, with the tracks saved in its files.
 */
@OptIn(UnstableApi::class)
class SavedMusic private constructor(
    comicInfo: ComicInfo,
    private val dataSourceFactory: DataSource.Factory,
    private val trackUris: Map<String, Uri>,
) {

    private val musicUrls = comicInfo.musicUrls()

    /**
     * The files of the saved tracks, which aren't pages.
     */
    val files: Set<String> = comicInfo.musicTrackFiles().values.toSet()

    fun addTo(pages: List<ReaderPage>) {
        pages.forEach { it.musicUrl = musicUrls[it.index] }
    }

    /**
     * The saved track at [url], or null when it isn't in the chapter.
     */
    fun getMusicSource(url: String): MediaSource? {
        val uri = trackUris[url] ?: return null
        return ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(MediaItem.fromUri(uri))
    }

    companion object {

        fun fromDirectory(context: Context, xml: XML, dir: UniFile): SavedMusic? {
            return readOrNull {
                val files = dir.listFiles().orEmpty().associateBy { it.name }
                val comicInfo = files[COMIC_INFO_FILE]?.openInputStream()?.use(xml::parseComicInfo)
                if (comicInfo?.hasMusic != true) return null
                val trackUris = comicInfo.musicTrackFiles()
                    .mapNotNull { (url, filename) -> files[filename]?.let { url to it.uri } }
                    .toMap()
                SavedMusic(comicInfo, DefaultDataSource.Factory(context), trackUris)
            }
        }

        fun fromArchive(context: Context, xml: XML, file: UniFile, reader: ArchiveReader): SavedMusic? {
            return readOrNull {
                val comicInfo = reader.getInputStream(COMIC_INFO_FILE)?.use(xml::parseComicInfo)
                if (comicInfo?.hasMusic != true) return null
                val entries = reader.useEntries { entries -> entries.filter { it.isFile }.map { it.name }.toSet() }
                val trackFiles = comicInfo.musicTrackFiles().filterValues { it in entries }
                val dataSourceFactory = DataSource.Factory {
                    ByteArrayDataSource { uri -> file.readArchiveEntry(context, trackFiles.getValue(uri.toString())) }
                }
                SavedMusic(comicInfo, dataSourceFactory, trackFiles.mapValues { (url, _) -> Uri.parse(url) })
            }
        }

        private inline fun readOrNull(read: () -> SavedMusic?): SavedMusic? {
            return try {
                read()
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Failed to read the music in $COMIC_INFO_FILE" }
                null
            }
        }

        // A reader of its own, as the track can play on after the chapter is recycled and its reader closed
        private fun UniFile.readArchiveEntry(context: Context, name: String): ByteArray {
            return archiveReader(context).use { reader ->
                val entry = reader.getInputStream(name) ?: throw FileNotFoundException(name)
                entry.use(InputStream::readBytes)
            }
        }
    }
}
