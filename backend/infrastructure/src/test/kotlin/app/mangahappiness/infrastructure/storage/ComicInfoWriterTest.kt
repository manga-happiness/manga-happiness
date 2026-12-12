package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ChapterMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

class ComicInfoWriterTest {
    @Test
    fun `writes compatible ordered fields and escapes snapshot text`() {
        val series = "Manga & <Friends> \"😀\""
        val bytes =
            ComicInfoWriter.write(
                ChapterMetadata(series, "Capítulo\u000145", "45.5", "Synopsis", listOf("Action", "Drama"), "ongoing", "pt-br"),
                3,
            )
        val document = parse(bytes)
        assertEquals("ComicInfo", document.documentElement.tagName)
        assertEquals(series, document.text("Series"))
        assertEquals("Capítulo45", document.text("Title"))
        assertEquals("45.5", document.text("Number"))
        assertEquals("Synopsis", document.text("Summary"))
        assertEquals("Action, Drama", document.text("Genre"))
        assertEquals("pt-br", document.text("LanguageISO"))
        assertEquals("3", document.text("PageCount"))
        val status = document.getElementsByTagNameNS(XMLConstants.W3C_XML_SCHEMA_NS_URI, "PublishingStatusTachiyomi")
        assertEquals("Ongoing", status.item(0).textContent)
        assertEquals("ty", status.item(0).prefix)
        val children = document.documentElement.childNodes
        assertEquals(
            listOf("Title", "Series", "Number", "Summary", "Genre", "LanguageISO", "PageCount", "Pages", "ty:PublishingStatusTachiyomi"),
            (0 until children.length).map(children::item).filter { it.nodeType == Node.ELEMENT_NODE }.map { it.nodeName },
        )
        val pages = document.getElementsByTagName("Page")
        assertEquals(listOf("0", "1", "2"), (0 until pages.length).map { (pages.item(it) as Element).getAttribute("Image") })
        assertFalse(bytes.decodeToString().contains("<!DOCTYPE"))
        assertFalse(bytes.decodeToString().contains("<Web"))
        assertFalse(bytes.decodeToString().contains("<Writer"))
    }

    @Test
    fun `omits unavailable fields and never infers a chapter number from the title`() {
        val document = parse(ComicInfoWriter.write(ChapterMetadata("Series", "Chapter 45", status = "unknown", language = "pt_BR"), 1))
        listOf("Number", "Summary", "Genre", "LanguageISO", "ty:PublishingStatusTachiyomi").forEach {
            assertEquals(0, document.getElementsByTagName(it).length)
        }
    }

    @Test
    fun `fits escaped supplementary text and drops oversized genres`() {
        val description = "😀&".repeat(220_000)
        val metadata = ChapterMetadata("Series", "Chapter", description = description)
        val bytes = ComicInfoWriter.write(metadata, 1)
        val summary = parse(bytes).text("Summary")
        assertTrue(bytes.size <= ComicInfoWriter.MAX_BYTES)
        assertTrue(summary.isNotEmpty() && summary.length < description.length && description.startsWith(summary))
        assertFalse(summary.last().isHighSurrogate())

        val oversized = ComicInfoWriter.write(metadata.copy(genres = listOf("&".repeat(ComicInfoWriter.MAX_BYTES))), 1)
        val document = parse(oversized)
        assertEquals(0, document.getElementsByTagName("Summary").length)
        assertEquals(0, document.getElementsByTagName("Genre").length)
        val terminator = "Before ]]> after"
        assertEquals(terminator, parse(ComicInfoWriter.write(metadata.copy(description = terminator), 1)).text("Summary"))
    }

    private fun parse(bytes: ByteArray): Document =
        DocumentBuilderFactory
            .newDefaultNSInstance()
            .newDocumentBuilder()
            .parse(bytes.inputStream())

    private fun Document.text(name: String): String = getElementsByTagName(name).item(0).textContent
}
