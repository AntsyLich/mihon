package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import nl.adaptivity.xmlutil.ExperimentalXmlUtilApi
import nl.adaptivity.xmlutil.core.KtXmlReader
import nl.adaptivity.xmlutil.serialization.XML
import org.junit.jupiter.api.Test
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.getComicInfo
import tachiyomi.core.metadata.comicinfo.pageIndexes
import java.io.StringReader

class ComicInfoMusicTest {

    // As the app configures it
    private val xml = XML.v1 {
        policy {
            ignoreUnknownChildren()
            autoPolymorphic = true
        }
        setIndent(2)
    }

    private val manga = SManga.create().apply {
        url = "/manga"
        title = "Manga"
    }

    @Test
    fun `writes music as tracks`() {
        val music = ComicInfo.Music(
            listOf(
                ComicInfo.Track(key = "a", file = "music_01.mp3", pages = "1,2,5"),
                ComicInfo.Track(key = "b", file = null, pages = "3"),
            ),
        )
        val comicInfo = manga.getComicInfo().copy(music = music)

        val encoded = xml.encodeToString(ComicInfo.serializer(), comicInfo)

        encoded shouldContain """
            |  <mh:Music xmlns:mh="http://www.w3.org/2001/XMLSchema">
            |    <mh:Track Key="a" File="music_01.mp3" Pages="1,2,5" />
            |    <mh:Track Key="b" Pages="3" />
            |  </mh:Music>
        """.trimMargin()
        decode(encoded) shouldBe comicInfo
    }

    @Test
    fun `writes nothing for chapters without music`() {
        val encoded = xml.encodeToString(ComicInfo.serializer(), manga.getComicInfo())

        encoded.contains("Music") shouldBe false
        decode(encoded).music shouldBe null
    }

    @Test
    fun `reads the rest of a file with malformed music`() {
        val decoded = decode(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <ComicInfo xmlns:xsd="http://www.w3.org/2001/XMLSchema">
              <Title>Chapter 1</Title>
              <mh:Music xmlns:mh="http://www.w3.org/2001/XMLSchema" Version="x">
                <mh:Track Key="a" File="music_01.mp3" Pages="0, x,-, 2.5,,3" Loop="yes" />
                <mh:Track Key="b"><mh:Unknown /></mh:Track>
                <mh:Other Key="c" Pages="4" />
              </mh:Music>
              <Number>1</Number>
            </ComicInfo>
            """.trimIndent(),
        )

        decoded.title shouldBe ComicInfo.Title("Chapter 1")
        decoded.number shouldBe ComicInfo.Number("1")
        decoded.music?.tracks?.map { it.key to it.pageIndexes() } shouldBe
            listOf("a" to listOf(0, 3), "b" to emptyList())
    }

    // The default reader is Android's, which unit tests don't have
    @OptIn(ExperimentalXmlUtilApi::class)
    private fun decode(text: String) = xml.decodeFromReader(ComicInfo.serializer(), KtXmlReader(StringReader(text)))
}
