package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ChapterMetadata
import java.io.ByteArrayOutputStream
import java.io.StringWriter
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.stream.XMLOutputFactory
import javax.xml.stream.XMLStreamWriter

internal object ComicInfoWriter {
    const val NAME = "ComicInfo.xml"
    const val MAX_BYTES = 1024 * 1024
    private val SERIES = Regex("<Series>[^<]*</Series>")

    fun write(
        metadata: ChapterMetadata,
        pageCount: Int,
    ): ByteArray {
        val summary = clean(metadata.description)
        val genre =
            metadata.genres
                .mapNotNull(::clean)
                .joinToString(", ")
                .takeIf { it.isNotEmpty() }
        val withoutSummary = render(metadata, pageCount, null, genre)
        if (withoutSummary.size > MAX_BYTES) {
            return render(metadata, pageCount, null, null).also {
                if (it.size > MAX_BYTES) throw FileFailure("OUTPUT_METADATA_LIMIT")
            }
        }
        if (summary == null) return withoutSummary
        if (summary.length <= MAX_BYTES - withoutSummary.size) {
            val full = render(metadata, pageCount, summary, genre)
            if (full.size <= MAX_BYTES) return full
        }

        // A code point takes at least one byte, so longer prefixes cannot fit.
        val maxLength = minOf(summary.codePointCount(0, summary.length), MAX_BYTES - withoutSummary.size)
        var low = 1
        var high = maxLength
        var best = withoutSummary
        while (low <= high) {
            val count = (low + high) / 2
            val candidate = render(metadata, pageCount, summary.substring(0, summary.offsetByCodePoints(0, count)), genre)
            if (candidate.size <= MAX_BYTES) {
                best = candidate
                low = count + 1
            } else {
                high = count - 1
            }
        }
        return best
    }

    /**
     * [comicInfo], written by [write], with the work name [series] and every other byte as it was; null
     * when it already has that name or has no `Series` to change.
     */
    fun withSeries(
        comicInfo: ByteArray,
        series: String,
    ): ByteArray? {
        val name = clean(series) ?: return null
        val text = comicInfo.toString(Charsets.UTF_8)
        // The element comes before any free text, and `<` is escaped inside `Title`, so the first match is the element.
        val current = SERIES.find(text) ?: return null
        val changed = text.replaceRange(current.range, seriesElement(name))
        if (changed == text) return null
        return changed.toByteArray(Charsets.UTF_8).also { if (it.size > MAX_BYTES) throw FileFailure("OUTPUT_METADATA_LIMIT") }
    }

    private fun seriesElement(name: String): String {
        val output = StringWriter()
        val xml = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(output)
        try {
            xml.element("Series", name)
        } finally {
            xml.close()
        }
        return output.toString()
    }

    private fun render(
        metadata: ChapterMetadata,
        pageCount: Int,
        summary: String?,
        genre: String?,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val xml = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(output, "UTF-8")
        try {
            xml.writeStartDocument("UTF-8", "1.0")
            xml.writeStartElement("ComicInfo")
            xml.writeNamespace("xsi", XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI)
            xml.writeNamespace("xsd", XMLConstants.W3C_XML_SCHEMA_NS_URI)
            xml.writeNamespace("ty", XMLConstants.W3C_XML_SCHEMA_NS_URI)
            xml.element("Title", clean(metadata.title))
            xml.element("Series", clean(metadata.series))
            xml.element("Number", clean(metadata.number))
            xml.longText("Summary", summary)
            xml.longText("Genre", genre)
            xml.element(
                "LanguageISO",
                metadata.language?.takeIf { Locale.forLanguageTag(it).toLanguageTag().equals(it, ignoreCase = true) },
            )
            xml.element("PageCount", pageCount.toString())
            xml.writeStartElement("Pages")
            repeat(pageCount) { index ->
                xml.writeEmptyElement("Page")
                xml.writeAttribute("Image", index.toString())
            }
            xml.writeEndElement()
            status(metadata.status)?.let {
                xml.writeStartElement("ty", "PublishingStatusTachiyomi", XMLConstants.W3C_XML_SCHEMA_NS_URI)
                xml.writeCharacters(it)
                xml.writeEndElement()
            }
            xml.writeEndElement()
            xml.writeEndDocument()
        } finally {
            xml.close()
        }
        return output.toByteArray()
    }

    private fun XMLStreamWriter.element(
        name: String,
        value: String?,
    ) {
        if (value == null) return
        writeStartElement(name)
        writeCharacters(value)
        writeEndElement()
    }

    private fun XMLStreamWriter.longText(
        name: String,
        value: String?,
    ) {
        if (value == null) return
        writeStartElement(name)
        // Large text with many XML metacharacters can exhaust JDK readers' entity budget.
        var offset = 0
        while (true) {
            val end = value.indexOf("]]>", offset)
            if (end < 0) break
            writeCData(value.substring(offset, end + 2))
            offset = end + 2
        }
        writeCData(value.substring(offset))
        writeEndElement()
    }

    private fun clean(value: String?): String? =
        value?.let {
            buildString {
                it.codePoints().forEach { code ->
                    if (code == 9 || code == 10 || code == 13 ||
                        code in 0x20..0xD7FF || code in 0xE000..0xFFFD || code in 0x10000..0x10FFFF
                    ) {
                        appendCodePoint(code)
                    }
                }
            }.takeUnless(String::isBlank)
        }

    private fun status(value: String?): String? =
        when (value) {
            "ongoing" -> "Ongoing"
            "completed" -> "Completed"
            "hiatus" -> "On hiatus"
            "cancelled" -> "Cancelled"
            else -> null
        }
}
