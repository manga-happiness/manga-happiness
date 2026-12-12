package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SourceCatalogJsonTest {
    private val source =
        AvailableSource(
            SourceDescriptor(
                "pt.taosect",
                "Tao Sect",
                "pt-br",
                "1.0.0",
                mapOf("popular" to true),
                upstreamIdentity = "offline",
                acceptedUpstreamSourceIds = listOf("784276282691018699", "2254206691424219256"),
            ),
            1,
            2,
            "a".repeat(64),
            2048,
            true,
            null,
            false,
            SourcePackageReference("""{"manifest":{}}"""),
        )

    @Test
    fun `accepted upstream source IDs survive a round trip and define the primary ID`() {
        val decoded = SourceCatalogJson.decode(SourceCatalogJson.encode(source))
        assertEquals(source, decoded)
        assertNull(decoded.descriptor.upstreamSourceId)
        assertEquals("784276282691018699", decoded.descriptor.primaryUpstreamSourceId)
        assertEquals(setOf("784276282691018699", "2254206691424219256"), decoded.descriptor.upstreamSourceIds)
    }

    @Test
    fun `a snapshot written before accepted IDs existed reads an empty list`() {
        val legacy =
            SourceCatalogJson
                .encode(source.copy(descriptor = source.descriptor.copy(upstreamSourceId = "3930085636692943299")))
                .replace(""","acceptedUpstreamSourceIds":["784276282691018699","2254206691424219256"]""", "")
        check("acceptedUpstreamSourceIds" !in legacy)
        val descriptor = SourceCatalogJson.decode(legacy).descriptor
        assertEquals(emptyList<String>(), descriptor.acceptedUpstreamSourceIds)
        assertEquals("3930085636692943299", descriptor.primaryUpstreamSourceId)
        assertEquals(setOf("3930085636692943299"), descriptor.upstreamSourceIds)
    }
}
