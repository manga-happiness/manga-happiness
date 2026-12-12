package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.GZIPOutputStream

class SharedPackageStoreTest {
    @TempDir lateinit var root: Path

    private fun manifest(
        id: String,
        version: String = "1.0.0",
        entrypoint: String = "index.mjs",
    ): JsonElement =
        JsonValues.parse(
            """{"manifestVersion":1,"id":"$id","name":"Shared","language":"${id.substringBefore('.')}","version":"$version",""" +
                """"entrypoint":"$entrypoint","capabilities":{"popular":true,"latestUpdates":false,"filters":false,""" +
                """"dynamicFilters":false,"preferences":false,"browserVerification":false,"imageUrlResolution":false}}""",
        )

    private fun archive(
        offer: JsonElement,
        entries: Map<String, String>,
        packageVersion: Long = 1,
    ): PackageArchiveStaging.Archive {
        val bytes = tarGz(entries)
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val file = root.resolve("$hash-${offer.field("id").asText()}.tar.gz")
        Files.write(file, bytes)
        return PackageArchiveStaging.Archive(file, bytes.size.toLong(), hash, packageVersion, offer)
    }

    private fun declaration(vararg manifests: JsonElement) = JsonValues.encode(mapOf("sources" to manifests.toList()))

    private val english = manifest("en.shared")
    private val portuguese = manifest("pt.shared")
    private val shared get() = mapOf("sources.json" to declaration(english, portuguese), "index.mjs" to "export const sources = {};")

    @Test
    fun `validates the offer against the sources a package declares`() {
        val files = PackageArchiveValidator().extract(archive(portuguese, shared), root.resolve("valid")) { false }
        assertTrue(files.any { it.path == "sources.json" })
        for ((name, invalid) in mapOf(
            "outside" to archive(manifest("fr.shared"), shared),
            "missing-declaration" to archive(english, mapOf("index.mjs" to "")),
            "repeated" to archive(english, mapOf("sources.json" to declaration(english, english), "index.mjs" to "")),
            "mixed-versions" to
                archive(english, mapOf("sources.json" to declaration(english, manifest("pt.shared", "1.0.1")), "index.mjs" to "")),
            "mixed-entrypoints" to
                archive(
                    english,
                    mapOf(
                        "sources.json" to declaration(english, manifest("pt.shared", entrypoint = "o.mjs")),
                        "index.mjs" to "",
                    ),
                ),
            "empty" to archive(english, mapOf("sources.json" to """{"sources":[]}""", "index.mjs" to "")),
        )) {
            val error =
                assertThrows(DistributionFailure::class.java) { PackageArchiveValidator().extract(invalid, root.resolve(name)) { false } }
            assertEquals("INVALID_SOURCE_PACKAGE", error.code, name)
        }
        val unknown = archive(english, shared, packageVersion = 2)
        assertEquals(
            "INCOMPATIBLE_SOURCE_CONTRACT",
            assertThrows(
                DistributionFailure::class.java,
            ) { PackageArchiveValidator().extract(unknown, root.resolve("unknown")) { false } }.code,
        )
    }

    @Test
    fun `stores a shared package once and keeps it while any installation references it`() {
        val distribution = HttpSourceRepositoryDistribution()
        val headers = MemoryRepositoryHeaderStore(distribution::validateHeaders)
        val staging = PackageArchiveStaging(root.resolve("staging"), distribution, headers)
        val content = root.resolve("content")
        val store = FileSourcePackageStore(content, staging)
        val first = archive(english, shared)
        val second = first.copy(manifest = portuguese)
        store.publishArchive(first)
        store.publishArchive(second)
        val reopened = FileSourcePackageStore(content, staging)
        reopened.read(first.sha256) { stored ->
            assertTrue(reopened.declares(stored, english))
            assertTrue(reopened.declares(stored, portuguese))
            assertFalse(reopened.declares(stored, manifest("fr.shared")))
        }
        assertEquals(
            "INVALID_SOURCE_PACKAGE",
            assertThrows(SourceFailure::class.java) { reopened.publishArchive(first.copy(manifest = manifest("fr.shared"))) }.code,
        )
        reopened.collect(setOf(first.sha256))
        assertTrue(Files.isDirectory(content.resolve(first.sha256)))
        reopened.collect(emptySet())
        assertFalse(Files.exists(content.resolve(first.sha256)))
    }

    private fun tarGz(entries: Map<String, String>): ByteArray {
        val tar = ByteArrayOutputStream()
        for ((name, text) in entries) {
            val data = text.toByteArray()
            val header = ByteArray(512)

            fun put(
                offset: Int,
                value: String,
            ) = value.toByteArray().copyInto(header, offset)
            put(0, name)
            put(100, "0000644\u0000")
            put(108, "0000000\u0000")
            put(116, "0000000\u0000")
            put(124, data.size.toString(8).padStart(11, '0') + "\u0000")
            put(136, "00000000000\u0000")
            header.fill(32, 148, 156)
            put(156, "0")
            put(257, "ustar\u0000")
            put(263, "00")
            put(148, header.sumOf { it.toInt() and 0xff }.toString(8).padStart(6, '0') + "\u0000 ")
            tar.write(header)
            tar.write(data)
            tar.write(ByteArray((512 - data.size % 512) % 512))
        }
        tar.write(ByteArray(1024))
        return ByteArrayOutputStream().also { output -> GZIPOutputStream(output).use { it.write(tar.toByteArray()) } }.toByteArray()
    }
}
