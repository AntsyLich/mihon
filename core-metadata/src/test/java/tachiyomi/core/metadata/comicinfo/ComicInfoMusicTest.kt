package tachiyomi.core.metadata.comicinfo

import io.kotest.matchers.shouldBe
import nl.adaptivity.xmlutil.XmlDeclMode
import nl.adaptivity.xmlutil.core.KtXmlReader
import nl.adaptivity.xmlutil.core.XmlVersion
import nl.adaptivity.xmlutil.serialization.XML
import org.junit.jupiter.api.Test
import java.io.StringReader

class ComicInfoMusicTest {

    // The app's configuration
    private val xml = XML.v1 {
        policy {
            ignoreUnknownChildren()
            autoPolymorphic = true
        }
        xmlDeclMode = XmlDeclMode.Charset
        xmlVersion = XmlVersion.XML10
        setIndent(2)
    }

    @Test
    fun `writes music as tracks`() {
        val music = comicInfoMusic(listOf(null, "a", "a", "b", null, "a"), mapOf("a" to "music_001"))
        val encoded = xml.encodeToString(ComicInfo.serializer(), comicInfo(music))
        encoded shouldBe """
            <?xml version='1.0' encoding='UTF-8' ?>
            <ComicInfo xmlns:xsd="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <Title>Chapter 1</Title>
              <ty:PublishingStatusTachiyomi xmlns:ty="http://www.w3.org/2001/XMLSchema">Ongoing</ty:PublishingStatusTachiyomi>
              <mh:Music xmlns:mh="http://www.w3.org/2001/XMLSchema">
                <mh:Track Url="a" File="music_001" Pages="1,2,5" />
                <mh:Track Url="b" Pages="3" />
              </mh:Music>
            </ComicInfo>
        """.trimIndent()
        val decoded = decode(encoded)
        decoded shouldBe comicInfo(music)
        decoded.musicUrls() shouldBe mapOf(1 to "a", 2 to "a", 3 to "b", 5 to "a")
        decoded.musicTrackFiles() shouldBe mapOf("a" to "music_001")
        decoded.hasMusic shouldBe true
    }

    @Test
    fun `writes nothing for chapters without music`() {
        comicInfoMusic(listOf(null, null), emptyMap()) shouldBe null
        xml.encodeToString(ComicInfo.serializer(), comicInfo(null)) shouldBe """
            <?xml version='1.0' encoding='UTF-8' ?>
            <ComicInfo xmlns:xsd="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <Title>Chapter 1</Title>
              <ty:PublishingStatusTachiyomi xmlns:ty="http://www.w3.org/2001/XMLSchema">Ongoing</ty:PublishingStatusTachiyomi>
            </ComicInfo>
        """.trimIndent()
    }

    @Test
    fun `reads the rest of a file with pages written by other apps`() {
        val decoded = decode(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <ComicInfo xmlns:xsd="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <Title>Chapter 1</Title>
              <Pages>
                <Page Image="cover" Type="FrontCover" ImageWidth="800" DoublePage="maybe" Bookmark="" />
                <Page Image="1" ImageSize="1234"><Note>text</Note></Page>
                stray text
              </Pages>
              <Number>1</Number>
              <Translator>Group</Translator>
              <Year>2020</Year>
            </ComicInfo>
            """.trimIndent(),
        )
        decoded.title shouldBe ComicInfo.Title("Chapter 1")
        decoded.number shouldBe ComicInfo.Number("1")
        decoded.translator shouldBe ComicInfo.Translator("Group")
        decoded.year shouldBe ComicInfo.Year(2020)
        decoded.hasMusic shouldBe false
    }

    @Test
    fun `reads the rest of a file with malformed music`() {
        val decoded = decode(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <ComicInfo xmlns:xsd="http://www.w3.org/2001/XMLSchema" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <Title>Chapter 1</Title>
              <mh:Music xmlns:mh="http://www.w3.org/2001/XMLSchema" Version="x">
                <mh:Track Url="a" File="music_001" Pages="0, x,-, 2.5,,3" Loop="yes" />
                <mh:Track File="orphan" Pages="1" />
                <mh:Track Url="b" Pages="" />
                <mh:Track Url="c"><mh:Unknown /></mh:Track>
                <mh:Other Url="d" Pages="4" />
                stray text
              </mh:Music>
              <Number>1</Number>
              <Translator>Group</Translator>
              <Year>2020</Year>
            </ComicInfo>
            """.trimIndent(),
        )
        decoded.title shouldBe ComicInfo.Title("Chapter 1")
        decoded.number shouldBe ComicInfo.Number("1")
        decoded.translator shouldBe ComicInfo.Translator("Group")
        decoded.year shouldBe ComicInfo.Year(2020)
        decoded.musicUrls() shouldBe mapOf(0 to "a", 3 to "a")
        decoded.musicTrackFiles() shouldBe mapOf("a" to "music_001")
    }

    private fun decode(string: String) = xml.decodeFromReader(ComicInfo.serializer(), KtXmlReader(StringReader(string)))

    private fun comicInfo(music: ComicInfo.Music?) = ComicInfo(
        title = ComicInfo.Title("Chapter 1"),
        series = null,
        number = null,
        volume = null,
        summary = null,
        writer = null,
        penciller = null,
        inker = null,
        colorist = null,
        letterer = null,
        coverArtist = null,
        translator = null,
        genre = null,
        tags = null,
        web = null,
        languageISO = null,
        manga = null,
        year = null,
        month = null,
        day = null,
        publishingStatus = ComicInfo.PublishingStatusTachiyomi("Ongoing"),
        categories = null,
        source = null,
        music = music,
    )
}
