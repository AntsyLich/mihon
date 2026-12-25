package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import logcat.LogPriority
import mihon.core.archive.ArchiveReader
import mihon.core.archive.archiveReader
import nl.adaptivity.xmlutil.serialization.XML
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.pageIndexes
import tachiyomi.core.metadata.comicinfo.parseComicInfo
import java.io.FilterInputStream
import java.io.InputStream

/** The [tracks] a chapter on disk lists in its ComicInfo.xml, with those saved in the chapter opened by [files]. */
internal class SavedMusic private constructor(
    private val tracks: List<ComicInfo.Track>,
    private val files: Map<String, () -> InputStream>,
    private val chapterUri: Uri,
) {

    /** Whether the file called [name] is a track, and so not a page. */
    fun isTrack(name: String?): Boolean = name in files

    /** Gives [pages] their music. A track that isn't saved in the chapter is left to stream. */
    fun addTo(pages: List<ReaderPage>) {
        tracks.forEach { track ->
            track.pageIndexes().mapNotNull(pages::getOrNull).forEach { page ->
                // Every chapter can use the same file names
                page.musicKey = track.key ?: track.file?.let { "$chapterUri/$it" }
                page.musicStream = files[track.file]
            }
        }
    }

    companion object {

        fun fromDirectory(xml: XML, directory: UniFile): SavedMusic? = readOrNull {
            val tracks = xml.readTracks(directory.findFile(COMIC_INFO_FILE)?.openInputStream())
                ?: return@readOrNull null
            val files = directory.listFiles().orEmpty().associateBy { it.name }
            val trackFiles = tracks.mapNotNull { files[it.file] }
            SavedMusic(tracks, trackFiles.associate { it.name!! to it::openInputStream }, directory.uri)
        }

        fun fromArchive(context: Context, xml: XML, file: UniFile, reader: ArchiveReader): SavedMusic? = readOrNull {
            val tracks = xml.readTracks(reader.getInputStream(COMIC_INFO_FILE)) ?: return@readOrNull null
            val entryNames = reader.useEntries { entries -> entries.mapTo(HashSet()) { it.name } }
            val trackNames = tracks.mapNotNull { it.file }.filter { it in entryNames }
            SavedMusic(tracks, trackNames.associateWith { name -> { file.openTrackEntry(context, name) } }, file.uri)
        }

        private fun XML.readTracks(comicInfo: InputStream?) = comicInfo?.use(::parseComicInfo)?.music?.tracks

        // Read with a reader of its own, as the track can play on after the chapter's reader is closed
        private fun UniFile.openTrackEntry(context: Context, name: String): InputStream {
            val reader = archiveReader(context)
            val track = runCatching { reader.getInputStream(name)!! }.onFailure { reader.close() }.getOrThrow()
            return object : FilterInputStream(track) {
                override fun close() {
                    super.close()
                    reader.close()
                }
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
    }
}
