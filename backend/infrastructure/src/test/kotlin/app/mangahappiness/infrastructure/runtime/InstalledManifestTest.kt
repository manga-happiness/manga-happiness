package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** The verified package's manifest mirrors the SDK rule for accepted upstream source IDs. */
class InstalledManifestTest {
    private val capabilities =
        """{"popular":true,"latestUpdates":false,"filters":false,"dynamicFilters":false,"preferences":false,""" +
            """"browserVerification":false,"imageUrlResolution":false,"upstreamIdentity":"offline"}"""
    private val upstream =
        """"upstream":{"repository":"https://example.test/up","revision":"abc","path":"src/pt/mo","license":"Apache-2.0",""" +
            """"sourceId":"2253598980094211710"},"""

    private fun manifest(
        accepted: String?,
        adapted: Boolean = false,
    ) = JsonValues.parse(
        """{"manifestVersion":1,"id":"pt.taosect","name":"Tao Sect","language":"pt-br","version":"1.0.0",""" +
            """"entrypoint":"index.mjs","capabilities":$capabilities,""" + (if (adapted) upstream else "") +
            """"nsfw":false""" + (accepted?.let { ""","acceptedUpstreamSourceIds":$it""" } ?: "") + "}",
    ) as JsonObject

    @Test
    fun `an original source keeps accepted IDs without an upstream and the first one is primary`() {
        val descriptor = InstalledManifest.descriptor(manifest("""["784276282691018699","2254206691424219256"]"""))
        assertNull(descriptor.upstreamSourceId)
        assertEquals(listOf("784276282691018699", "2254206691424219256"), descriptor.acceptedUpstreamSourceIds)
        assertEquals("784276282691018699", descriptor.primaryUpstreamSourceId)
        assertEquals(emptyList<String>(), InstalledManifest.descriptor(manifest(null)).acceptedUpstreamSourceIds)
    }

    @Test
    fun `an adaptation keeps upstream sourceId as primary`() {
        val descriptor = InstalledManifest.descriptor(manifest("""["3930085636692943299","3636158728504296715"]""", adapted = true))
        assertEquals("2253598980094211710", descriptor.primaryUpstreamSourceId)
        assertEquals(setOf("2253598980094211710", "3930085636692943299", "3636158728504296715"), descriptor.upstreamSourceIds)
    }

    @Test
    fun `invalid accepted IDs fail as an invalid source manifest`() {
        val invalid =
            listOf(
                "[]",
                """["784276282691018699","784276282691018699"]""",
                """["tao-sect"]""",
                """["0784276282691018699"]""",
                """["+784276282691018699"]""",
                """["-0"]""",
                """["9223372036854775808"]""",
                """["-9223372036854775809"]""",
                "[7]",
                "\"784276282691018699\"",
                (1..17).joinToString(",", "[", "]") { "\"$it\"" },
            )
        for (accepted in invalid) {
            val failure = assertThrows(SourceFailure::class.java) { InstalledManifest.descriptor(manifest(accepted)) }
            assertEquals("INVALID_SOURCE_MANIFEST", failure.code, accepted)
        }
        val repeated =
            assertThrows(SourceFailure::class.java) { InstalledManifest.descriptor(manifest("""["2253598980094211710"]""", true)) }
        assertEquals("INVALID_SOURCE_MANIFEST", repeated.code)
    }
}
