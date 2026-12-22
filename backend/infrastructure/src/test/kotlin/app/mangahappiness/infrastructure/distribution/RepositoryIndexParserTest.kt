package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.json.JsonValues.array
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files
import java.nio.file.Path

class RepositoryIndexParserTest {
    private val parser = RepositoryIndexParser()
    private val url = "https://example.test/catalog/index.json"
    private val fixture =
        Files.readString(Path.of(System.getProperty("manga.project.root"), "fixtures/distribution/repository-index.json"))

    @Test
    fun `shares published contract fixture with SDK`() {
        val result = parse(fixture)
        val source = result.catalog.sources.single()
        assertEquals("Distribution fixture", result.catalog.name)
        assertEquals("9223372036854775807", source.descriptor.id)
        assertEquals("9007199254740993.0.0-rc.1+fixture", source.descriptor.version)
        assertTrue(source.compatible)
        assertTrue(source.nsfw)
        assertFalse(result.json.contains("repositoryUrl"))
        assertEquals(url, JsonValues.parse(source.reference.json).field("repositoryUrl").asText())
    }

    @Test
    fun `minimum SDK is optional and accepts only SemVer without a pre-release`() {
        fun indexWithMinimumSdk(value: String) =
            fixture.replace("\"manifestVersion\": 1,", "\"manifestVersion\": 1, \"minimumSdk\": $value,")

        assertEquals(
            null,
            parse(fixture)
                .catalog.sources
                .single()
                .descriptor.minimumSdk,
        )
        assertEquals(
            "1.2.0+build-info",
            parse(indexWithMinimumSdk("\"1.2.0+build-info\""))
                .catalog.sources
                .single()
                .descriptor.minimumSdk,
        )
        for (value in listOf("null", "1", "\"1.2\"", "\"01.2.0\"", "\"1.2.0-edge.42\"", "\"1.2.0\\n\"")) {
            assertFailure("INVALID_SOURCE_MANIFEST", indexWithMinimumSdk(value))
        }
    }

    @Test
    fun `browser automation requires a minimum SDK of at least 1_2_0`() {
        fun index(
            minimumSdk: String?,
            automation: String = "true",
        ) = fixture
            .replace("\"capabilities\": {", "\"capabilities\": { \"browserAutomation\": $automation,")
            .let { text ->
                minimumSdk?.let { text.replace("\"manifestVersion\": 1,", "\"manifestVersion\": 1, \"minimumSdk\": \"$it\",") }
                    ?: text
            }

        for (minimumSdk in listOf(null, "1.1.0", "1.1.9")) {
            assertFailure("INVALID_SOURCE_MANIFEST", index(minimumSdk))
        }
        for (minimumSdk in listOf("1.2.0", "1.3.0", "2.0.0+build")) {
            val descriptor =
                parse(index(minimumSdk))
                    .catalog.sources
                    .single()
                    .descriptor
            assertEquals(true, descriptor.capabilities["browserAutomation"])
            assertEquals(minimumSdk, descriptor.minimumSdk)
        }
        assertEquals(
            false,
            parse(index(null, "false"))
                .catalog.sources
                .single()
                .descriptor.capabilities["browserAutomation"],
        )
        assertFailure("INVALID_SOURCE_MANIFEST", index("1.2.0", "\"yes\""))
    }

    @Test
    fun `an older runner cannot install a source that needs SDK 1_2_0`() {
        assertFalse(SourceLifecycleBusinessService.supportsSdk("1.2.0", "1.1.0"))
        assertTrue(SourceLifecycleBusinessService.supportsSdk("1.2.0", "1.2.0"))
        assertTrue(SourceLifecycleBusinessService.supportsSdk(null, "1.1.0"))
    }

    @Test
    fun `distinguishes empty catalogs malformed offers and unsupported contracts`() {
        assertTrue(parse("""{"indexVersion":1,"name":"Empty","sources":[]}""").catalog.sources.isEmpty())
        assertFailure("INVALID_SOURCE_INDEX", fixture.replace(" Distribution fixture ", " "))
        assertFailure("INVALID_SOURCE_INDEX", fixture + "{}")
        assertFailure("INVALID_SOURCE_MANIFEST", fixture.replace("9007199254740993.0.0-rc.1+fixture", "01.0.0"))
        assertFailure("INVALID_SOURCE_PACKAGE", fixture.replace("https://example.test", "file://"))
        assertFailure("INCOMPATIBLE_SOURCE_CONTRACT", fixture.replace("\"indexVersion\": 1", "\"indexVersion\": 2"))
        val offer =
            (JsonValues.parse(fixture) as JsonObject)
                .array("sources")!!
                .first()
                .toString()
        assertFailure("INVALID_SOURCE_INDEX", """{"indexVersion":1,"name":"Duplicate","sources":[$offer,$offer]}""")
        // The removed sdkApiVersion field no longer decides anything: only manifestVersion does.
        val removedField = fixture.replace("\"manifestVersion\": 1,", "\"manifestVersion\": 1, \"sdkApiVersion\": 2,")
        assertTrue(
            parse(removedField)
                .catalog.sources
                .single()
                .compatible,
        )
        assertFalse(
            parse(fixture.replace("\"manifestVersion\": 1", "\"manifestVersion\": 2"))
                .catalog.sources
                .single()
                .compatible,
        )
    }

    @Test
    fun `accepts one offer per source of a shared package and rejects disagreeing ones`() {
        val archive = """{"packageVersion":1,"url":"https://example.test/releases/all.shared/1.0.0/source.tar.gz","bytes":4096,"sha256":"${"b".repeat(
            64,
        )}"}"""
        val single = """{"packageVersion":1,"url":"https://example.test/releases/pt.single/1.0.0/source.tar.gz","bytes":2048,"sha256":"${"c".repeat(
            64,
        )}"}"""

        fun manifest(
            id: String,
            version: String = "1.0.0",
        ) = """{"manifestVersion":1,"id":"$id","name":"Shared","language":"en","version":"$version","entrypoint":"index.mjs",""" +
            """"capabilities":{"popular":true,"latestUpdates":false,"filters":false,"dynamicFilters":false,"preferences":false,""" +
            """"browserVerification":false,"imageUrlResolution":false}}"""

        fun index(vararg offers: Pair<String, String>) =
            """{"indexVersion":1,"name":"Shared","sources":[${offers.joinToString(
                ",",
            ) { """{"manifest":${it.first},"package":${it.second}}""" }}]}"""

        val sources =
            parse(
                index(manifest("en.shared") to archive, manifest("pt.shared") to archive, manifest("pt.single") to single),
            ).catalog.sources
        assertEquals(listOf("en.shared", "pt.shared", "pt.single"), sources.map { it.descriptor.id })
        assertTrue(sources.all { it.compatible })
        assertEquals(setOf(1L), sources.map { it.packageVersion }.toSet())
        assertFailure(
            "INVALID_SOURCE_INDEX",
            index(manifest("en.shared") to archive, manifest("pt.shared") to archive.replace("4096", "1")),
        )
        assertFailure("INVALID_SOURCE_INDEX", index(manifest("en.shared") to archive, manifest("pt.shared", "1.0.1") to archive))
        assertFailure(
            "INVALID_SOURCE_INDEX",
            index(
                manifest("en.shared") to archive,
                manifest("pt.shared") to archive.replace("\"bytes\"", "\"x\":1,\"bytes\"").replace("b".repeat(64), "d".repeat(64)),
            ),
        )
        assertFalse(
            parse(index(manifest("en.shared") to archive.replace("\"packageVersion\":1", "\"packageVersion\":2")))
                .catalog.sources
                .single()
                .compatible,
        )
    }

    @Test
    fun `reads the upstream identity mode and source ID and refuses an unknown mode`() {
        val archive = """{"packageVersion":1,"url":"https://example.test/releases/pt.flix/1.1.0/source.tar.gz","bytes":2048,"sha256":"${"c".repeat(
            64,
        )}"}"""

        fun index(mode: String) =
            """{"indexVersion":1,"name":"Flix","sources":[{"manifest":{"manifestVersion":1,"id":"pt.flix","name":"Flix",""" +
                """"language":"pt-BR","version":"1.1.0","entrypoint":"index.mjs","capabilities":{"popular":true,""" +
                """"latestUpdates":false,"filters":false,"dynamicFilters":false,"preferences":false,"browserVerification":false,""" +
                """"imageUrlResolution":false$mode},"upstream":{"repository":"https://example.test/up","revision":"abc",""" +
                """"path":"src/pt/flix","license":"Apache-2.0","sourceId":"6813136769153267900"}},"package":$archive}]}"""

        val descriptor =
            parse(index(""","upstreamIdentity":"offline""""))
                .catalog.sources
                .single()
                .descriptor
        assertEquals("offline", descriptor.upstreamIdentity)
        assertEquals("6813136769153267900", descriptor.upstreamSourceId)
        assertEquals(
            null,
            parse(index(""))
                .catalog.sources
                .single()
                .descriptor.upstreamIdentity,
        )
        assertFailure("INVALID_SOURCE_MANIFEST", index(""","upstreamIdentity":"sometimes""""))
        assertFailure("INVALID_SOURCE_MANIFEST", index(""","upstreamIdentity":true"""))
    }

    @Test
    fun `reads accepted upstream source IDs as the SDK does`() {
        val archive = """{"packageVersion":1,"url":"https://example.test/releases/pt.taosect/1.0.0/source.tar.gz","bytes":2048,"sha256":"${"d".repeat(
            64,
        )}"}"""
        val capabilities =
            """{"popular":true,"latestUpdates":false,"filters":false,"dynamicFilters":false,"preferences":false,""" +
                """"browserVerification":false,"imageUrlResolution":false,"upstreamIdentity":"offline"}"""
        val upstream =
            """"upstream":{"repository":"https://example.test/up","revision":"abc","path":"src/pt/mo","license":"Apache-2.0",""" +
                """"sourceId":"2253598980094211710"},"""

        fun index(
            accepted: String,
            adapted: Boolean = false,
        ) = """{"indexVersion":1,"name":"Fontes","sources":[{"manifest":{"manifestVersion":1,"id":"pt.taosect","name":"Tao Sect",""" +
            """"language":"pt-br","version":"1.0.0","entrypoint":"index.mjs","capabilities":$capabilities,""" +
            (if (adapted) upstream else "") + """"acceptedUpstreamSourceIds":$accepted},"package":$archive}]}"""

        val original =
            parse(index("""["784276282691018699","2254206691424219256"]"""))
                .catalog.sources
                .single()
                .descriptor
        assertEquals(null, original.upstreamSourceId)
        assertEquals(listOf("784276282691018699", "2254206691424219256"), original.acceptedUpstreamSourceIds)
        assertEquals("784276282691018699", original.primaryUpstreamSourceId)
        val adapted = parse(index("""["3930085636692943299","-9223372036854775808","0"]""", adapted = true)).catalog.sources.single()
        assertEquals("2253598980094211710", adapted.descriptor.primaryUpstreamSourceId)
        assertEquals(4, adapted.descriptor.upstreamSourceIds.size)
        assertTrue(adapted.reference.json.contains("acceptedUpstreamSourceIds"))
        assertEquals(
            16,
            parse(
                index(
                    (1..16).joinToString(",", "[", "]") {
                        "\"$it\""
                    },
                ),
            ).catalog.sources.single().descriptor.acceptedUpstreamSourceIds.size,
        )
        for (invalid in listOf(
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
        )) {
            assertFailure("INVALID_SOURCE_MANIFEST", index(invalid))
        }
        assertFailure("INVALID_SOURCE_MANIFEST", index("""["2253598980094211710"]""", adapted = true))
    }

    private fun parse(json: String) = parser.parse(json.toByteArray(), url)

    private fun assertFailure(
        code: String,
        json: String,
    ) {
        assertEquals(code, assertThrows<DistributionFailure> { parse(json) }.code)
    }
}
