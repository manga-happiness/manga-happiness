package app.mangahappiness.server.routes.opds

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import javax.xml.stream.XMLOutputFactory
import javax.xml.stream.XMLStreamWriter

/**
 * Writes OPDS 1.2 Atom feeds and the OpenSearch description with StAX. Every feed declares the Atom,
 * OPDS, OPDS-PSE and Dublin Core namespaces; dates are RFC 3339 in UTC, which is Atom's date construct.
 */
internal object OpdsAtomWriter {
    const val NAVIGATION = "application/atom+xml;profile=opds-catalog;kind=navigation"
    const val ACQUISITION = "application/atom+xml;profile=opds-catalog;kind=acquisition"
    const val OPENSEARCH = "application/opensearchdescription+xml"
    const val ACQUISITION_REL = "http://opds-spec.org/acquisition"
    const val IMAGE_REL = "http://opds-spec.org/image"
    const val THUMBNAIL_REL = "http://opds-spec.org/image/thumbnail"
    const val STREAM_REL = "http://vaemendis.net/opds-pse/stream"

    private const val ATOM = "http://www.w3.org/2005/Atom"
    private const val OPDS = "http://opds-spec.org/2010/catalog"
    private const val PSE = "http://vaemendis.net/opds-pse/ns"
    private const val DCTERMS = "http://purl.org/dc/terms/"
    private const val OPENSEARCH_NS = "http://a9.com/-/spec/opensearch/1.1/"
    private val factory: XMLOutputFactory = XMLOutputFactory.newFactory()

    fun write(feed: OpdsAtomFeed): ByteArray =
        document { xml ->
            xml.writeStartElement("feed")
            xml.writeDefaultNamespace(ATOM)
            xml.writeNamespace("opds", OPDS)
            xml.writeNamespace("pse", PSE)
            xml.writeNamespace("dcterms", DCTERMS)
            text(xml, "id", feed.id)
            text(xml, "title", feed.title)
            text(xml, "updated", date(feed.updated))
            xml.writeStartElement("author")
            text(xml, "name", "Manga Happiness")
            xml.writeEndElement()
            feed.links.forEach { link(xml, it) }
            feed.entries.forEach { entry(xml, it) }
            xml.writeEndElement()
        }

    /** The OpenSearch description whose single template searches the library by title. */
    fun openSearch(
        shortName: String,
        description: String,
        template: String,
    ): ByteArray =
        document { xml ->
            xml.writeStartElement("OpenSearchDescription")
            xml.writeDefaultNamespace(OPENSEARCH_NS)
            text(xml, "ShortName", shortName)
            text(xml, "Description", description)
            text(xml, "InputEncoding", "UTF-8")
            text(xml, "OutputEncoding", "UTF-8")
            xml.writeEmptyElement("Url")
            xml.writeAttribute("type", NAVIGATION)
            xml.writeAttribute("template", template)
            xml.writeEndElement()
        }

    /** An instant as an RFC 3339 date in UTC, to the second. */
    fun date(epochMillis: Long): String =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
            Instant.ofEpochMilli(epochMillis).truncatedTo(ChronoUnit.SECONDS).atOffset(ZoneOffset.UTC),
        )

    private fun entry(
        xml: XMLStreamWriter,
        entry: OpdsAtomEntry,
    ) {
        xml.writeStartElement("entry")
        text(xml, "title", entry.title)
        text(xml, "id", entry.id)
        text(xml, "updated", date(entry.updated))
        entry.author?.let {
            xml.writeStartElement("author")
            text(xml, "name", it)
            xml.writeEndElement()
        }
        entry.content?.let {
            xml.writeStartElement("content")
            xml.writeAttribute("type", "text")
            xml.writeCharacters(clean(it))
            xml.writeEndElement()
        }
        entry.links.forEach { link(xml, it) }
        xml.writeEndElement()
    }

    private fun link(
        xml: XMLStreamWriter,
        link: OpdsAtomLink,
    ) {
        xml.writeEmptyElement("link")
        xml.writeAttribute("rel", link.rel)
        xml.writeAttribute("href", link.href)
        xml.writeAttribute("type", link.type)
        link.title?.let { xml.writeAttribute("title", clean(it)) }
        link.pseCount?.let { xml.writeAttribute(PSE, "count", it.toString()) }
        link.pseLastRead?.let { xml.writeAttribute(PSE, "lastRead", it.toString()) }
        link.pseLastReadDate?.let { xml.writeAttribute(PSE, "lastReadDate", date(it)) }
    }

    private fun text(
        xml: XMLStreamWriter,
        name: String,
        value: String,
    ) {
        xml.writeStartElement(name)
        xml.writeCharacters(clean(value))
        xml.writeEndElement()
    }

    /** [value] without the characters XML 1.0 forbids, which editorial titles may carry. */
    private fun clean(value: String): String =
        value.filter { it == '\t' || it == '\n' || it == '\r' || it in '\u0020'..'\uD7FF' || it in '\uE000'..'\uFFFD' || it.isSurrogate() }

    private fun document(body: (XMLStreamWriter) -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        val xml = factory.createXMLStreamWriter(bytes, "UTF-8")
        xml.setPrefix("pse", PSE)
        xml.writeStartDocument("UTF-8", "1.0")
        body(xml)
        xml.writeEndDocument()
        xml.flush()
        xml.close()
        return bytes.toByteArray()
    }
}
