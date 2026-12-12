package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PackageArchiveValidatorTest {
    @TempDir lateinit var root: Path

    @Test
    fun `keeps an immutable publication through restart and collects only after transfers release it`() {
        val directory = root.resolve("fixtures")
        val archive = sharedPackages(directory).first().archive(directory)
        val distribution = HttpSourceRepositoryDistribution()
        val headers = MemoryRepositoryHeaderStore(distribution::validateHeaders)
        val staging = PackageArchiveStaging(root.resolve("staging"), distribution, headers)
        val content = root.resolve("content")
        val store = FileSourcePackageStore(content, staging)
        assertEquals("CANCELLED", assertThrows(SourceFailure::class.java) { store.publishArchive(archive) { true } }.code)
        store.publishArchive(archive)
        val reopened = FileSourcePackageStore(content, staging)
        reopened.publishArchive(archive)
        reopened.collect(setOf(archive.sha256))
        val inFlight = CountDownLatch(1)
        val release = CountDownLatch(1)
        Executors.newSingleThreadExecutor().use { worker ->
            val transfer =
                worker.submit<Boolean> {
                    reopened.read(archive.sha256) { packageContent ->
                        inFlight.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        Files.exists(packageContent.directory.resolve("sources.json"))
                    }
                }
            try {
                assertTrue(inFlight.await(5, TimeUnit.SECONDS))
                reopened.collect(emptySet())
                assertTrue(Files.exists(content.resolve(archive.sha256)))
            } finally {
                release.countDown()
            }
            assertTrue(transfer.get(5, TimeUnit.SECONDS))
        }
        reopened.collect(emptySet())
        assertFalse(Files.exists(content.resolve(archive.sha256)))
    }

    @Test
    fun `a published revision is readable by the group and writable only by its owner, whatever the umask`() {
        val directory = root.resolve("modes")
        val archive = sharedPackages(directory).first().archive(directory)
        val distribution = HttpSourceRepositoryDistribution()
        val staging =
            PackageArchiveStaging(root.resolve("staging"), distribution, MemoryRepositoryHeaderStore(distribution::validateHeaders))
        val content = root.resolve("content")
        FileSourcePackageStore(content, staging).publishArchive(archive)
        val revision = content.resolve(archive.sha256)
        Assumptions.assumeTrue("posix" in revision.fileSystem.supportedFileAttributeViews(), "POSIX modes only")
        Files.walk(revision).use { paths ->
            paths.forEach { path ->
                val expected = if (Files.isDirectory(path)) "rwxr-x---" else "rw-r-----"
                assertEquals(expected, PosixFilePermissions.toString(Files.getPosixFilePermissions(path)), path.toString())
            }
        }
    }

    @Test
    fun `shares package fixtures with standalone validation and rejects bounded expansion`() {
        val cases = sharedPackages(root.resolve("fixtures"))
        for (fixture in cases) {
            val output = root.resolve(fixture.field("name").asText())
            val archive = fixture.archive(root.resolve("fixtures"))
            if (fixture.field("accepted").asBoolean()) {
                val files = PackageArchiveValidator().extract(archive, output) { false }
                assertTrue(files.any { it.path == archive.manifest.field("entrypoint").asText() })
                assertTrue(files.any { it.path == "sources.json" })
            } else {
                val error =
                    assertThrows(DistributionFailure::class.java) {
                        PackageArchiveValidator().extract(archive, output) { false }
                    }
                assertEquals("INVALID_SOURCE_PACKAGE", error.code)
            }
        }
        val archive = cases.first().archive(root.resolve("fixtures"))
        for ((name, validator) in mapOf(
            "expansion" to PackageArchiveValidator(maxExpandedBytes = 1024),
            "entry-count" to PackageArchiveValidator(maxEntries = 1),
            "file-size" to PackageArchiveValidator(maxFileBytes = 32),
        )) {
            assertEquals(
                "INVALID_SOURCE_PACKAGE",
                assertThrows(DistributionFailure::class.java) {
                    validator.extract(archive, root.resolve(name)) { false }
                }.code,
            )
        }
        assertFalse(Files.exists(root.resolve("outside")))
    }

    @Test
    fun `refuses a package carrying a native addon before any source is loaded`() {
        val fixture = sharedPackages(root.resolve("fixtures")).single { it.field("name").asText() == "native-addon" }
        val output = root.resolve("native-addon")
        val error =
            assertThrows(DistributionFailure::class.java) {
                PackageArchiveValidator().extract(fixture.archive(root.resolve("fixtures")), output) { false }
            }
        assertEquals("INVALID_SOURCE_PACKAGE", error.code)
        assertEquals("Package archive contains a native addon", error.message)
        assertFalse(Files.exists(output.resolve("build/Release/addon.node")))
    }
}

internal fun sharedPackages(directory: Path): List<JsonElement> {
    val project = Path.of(System.getProperty("manga.project.root"))
    val fixture = project.resolve("packages/source-distribution/test/export-package-fixtures.mjs")
    val process = ProcessBuilder("node", fixture.toString(), directory.toString()).redirectErrorStream(true).start()
    try {
        check(process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0) {
            process.inputStream.bufferedReader().readText()
        }
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
    return JsonValues.parse(Files.readString(directory.resolve("cases.json"))) as JsonArray
}

internal fun JsonElement.archive(directory: Path): PackageArchiveStaging.Archive {
    val hash = field("hash").asText()
    return PackageArchiveStaging.Archive(directory.resolve("$hash.tar.gz"), field("bytes").asLong(), hash, 1, field("manifest") ?: JsonNull)
}
