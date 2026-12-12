package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.domain.models.source.SourcePackageReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicInteger

class PackageArchiveStagingTest {
    @TempDir
    lateinit var temporary: Path

    @Test
    fun `reopens verified archives and cleans only completed or interrupted owned staging`() {
        val bytes = ByteArray(100_000) { 71 }
        val archiveHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val calls = AtomicInteger()
        val http =
            FixtureEngine {
                calls.incrementAndGet()
                FixtureResponse(200, body = bytes)
            }
        val distribution = HttpSourceRepositoryDistribution(engine = http)
        val store = MemoryRepositoryHeaderStore(distribution::validateHeaders)
        val root = temporary.resolve("staging")
        val reference =
            SourcePackageReference(
                """{"repositoryUrl":"https://example.test/index.json","manifest":{},"package":{"packageVersion":1,
                |"url":"https://example.test/one.tar.gz","bytes":${bytes.size},"sha256":"$archiveHash"}}
                """.trimMargin(),
            )
        val original = PackageArchiveStaging(root, distribution, store)
        val archive =
            original.withArchive("keep", reference) {
                original.release("keep")
                assertTrue(Files.isRegularFile(it.file))
                it.file
            }
        val discard = original.withArchive("discard", reference) { it.file }
        val partial = root.resolve(digest("pending") + ".partial")
        Files.writeString(partial, "interrupted")
        val protected = Files.writeString(root.resolve("operator-note.txt"), "preserve")
        val reopened = PackageArchiveStaging(root, distribution, store)
        reopened.recover(listOf("keep", "pending"))
        assertTrue(Files.isRegularFile(archive))
        assertFalse(Files.exists(discard))
        assertFalse(Files.exists(partial))
        assertTrue(Files.exists(protected))
        reopened.withArchive("keep", reference) { assertTrue(bytes.contentEquals(Files.readAllBytes(it.file))) }
        assertEquals(2, calls.get())
        val cancelled =
            assertThrows<DistributionFailure> {
                reopened.withArchive("cancelled", reference, cancelled = { true }) { error("Cancelled before transfer") }
            }
        assertEquals("CANCELLED", cancelled.code)
        assertFalse(Files.exists(root.resolve(digest("cancelled") + ".partial")))
        assertFalse(Files.exists(root.resolve(digest("cancelled") + ".archive")))
    }

    private fun digest(value: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))
}
