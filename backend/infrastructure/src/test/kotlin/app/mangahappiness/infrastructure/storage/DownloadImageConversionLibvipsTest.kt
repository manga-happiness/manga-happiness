package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.images.LibvipsTestEnvironment
import app.mangahappiness.infrastructure.images.VipsImageEngine
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

/** Chapters converted while they are saved, against the real libvips of [LibvipsTestEnvironment]; skipped without it, unless CI requires it. */
@WithPersistence
class DownloadImageConversionLibvipsTest {
    @TempDir lateinit var directory: Path
    private lateinit var libvips: LibvipsTestEnvironment

    @BeforeEach
    fun setUp() {
        libvips = LibvipsTestEnvironment.open()
    }

    @AfterEach
    fun tearDown() {
        if (::libvips.isInitialized) libvips.close()
    }

    @Test
    fun `a PNG page of 800 by 20000 downloaded to WebP without splitting is saved as JPEG and the other pages as WebP`() {
        val database = PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource("source") }
        val repository = BusinessRepositories(database)
        // The outputs and the staged pages live in libvips' folder, which the engine can read.
        val downloads = libvips.directory
        val files = LocalDownloadFiles(downloads.resolve("staging"))
        repository.saveSettings(DownloadSettings(splitTallImages = false, imageEncoding = ImageEncoding.Webp(100)))

        fun reference(id: String) = SourceReference("source", id, """{"id":"$id"}""")
        val job =
            DownloadService(repository, repository, repository)
                .submit(
                    Manga(reference("manga"), "Title"),
                    listOf(Chapter(reference("tall"), "manga", "Chapter")),
                    sourceRevision = "fixture-a",
                ).single()
        val images = listOf(TestImages.png(800, 20_000), TestImages.bands(40, 60, listOf(0xff0000, 0x00ff00)))
        repository.replacePages(
            job.id,
            images.mapIndexed { index, bytes ->
                val page = DownloadPage(job.id, "tall:$index", index, reference("tall:$index"), operationId = "image-$index")
                val stored = files.receive(page, SourceImage("image/png", bytes.size.toLong(), ByteArrayInputStream(bytes))) { false }
                page.copy(
                    status = PageStatus.COMPLETE,
                    fileName = stored.fileName,
                    bytes = stored.bytes,
                    contentType = stored.contentType,
                    checksum = stored.checksum,
                )
            },
        )
        val engine = VipsImageEngine(libvips.command, downloads)
        val log = RecordingWorkLog()
        val processor =
            LocalChapterProcessor(downloads, files, ImageTransformer(engine), ImageEncodingWriter(engine, HeaderImageInspector()), log)
        val output = processor.process(job, repository.pages(job.id)) { false }
        // The size limit of WebP is no failure: no warning.
        assertNull(output.warning)
        ZipFile(downloads.resolve(output.path).toFile()).use { zip ->
            fun bytes(name: String) = zip.getInputStream(zip.getEntry(name)).use { it.readAllBytes() }
            assertEquals(
                listOf("000001__000001.jpg", "000002__000001.webp", "ComicInfo.xml", "manifest.json"),
                zip
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .toList(),
            )
            val tall = bytes("000001__000001.jpg")
            assertEquals("jpg" to (800 to 20_000), ImageHeaders.detect(tall) to ImageHeaders.dimensions(tall))
            val short = bytes("000002__000001.webp")
            assertEquals("webp" to (40 to 60), ImageHeaders.detect(short) to ImageHeaders.dimensions(short))
        }
        assertEquals(1, log.lines.size)
        assertTrue(
            log.lines.single().startsWith("INFO Image conversion (save): download ${job.id} ") &&
                log.lines.single().contains("to WEBP: 1 images converted, 1 as JPEG, 0 kept, "),
            log.lines.single(),
        )
    }

    @Test
    fun `WebP to PNG - a transparent WebP page saved as PNG keeps its size and alpha, a JPEG page outside the filter its bytes`() {
        val database = PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource("source") }
        val repository = BusinessRepositories(database)
        val downloads = libvips.directory
        val files = LocalDownloadFiles(downloads.resolve("staging"))
        repository.saveSettings(
            DownloadSettings(
                saveAsCbz = false,
                splitTallImages = false,
                imageEncoding = ImageEncoding.Png,
                imageSourceFormats = setOf(ImageFormat.WEBP),
            ),
        )

        fun reference(id: String) = SourceReference("source", id, """{"id":"$id"}""")
        val job =
            DownloadService(repository, repository, repository)
                .submit(
                    Manga(reference("manga"), "Title"),
                    listOf(Chapter(reference("png"), "manga", "Chapter")),
                    sourceRevision = "fixture-a",
                ).single()
        val webp = checkNotNull(javaClass.getResourceAsStream("/images/transparent.webp")).use { it.readAllBytes() }
        val jpeg = TestImages.jpegHeader(30, 40)
        val images = listOf("image/webp" to webp, "image/jpeg" to jpeg)
        repository.replacePages(
            job.id,
            images.mapIndexed { index, (type, bytes) ->
                val page = DownloadPage(job.id, "png:$index", index, reference("png:$index"), operationId = "image-$index")
                val stored = files.receive(page, SourceImage(type, bytes.size.toLong(), ByteArrayInputStream(bytes))) { false }
                page.copy(
                    status = PageStatus.COMPLETE,
                    fileName = stored.fileName,
                    bytes = stored.bytes,
                    contentType = stored.contentType,
                    checksum = stored.checksum,
                )
            },
        )
        val engine = VipsImageEngine(libvips.command, downloads)
        val log = RecordingWorkLog()
        val processor =
            LocalChapterProcessor(downloads, files, ImageTransformer(engine), ImageEncodingWriter(engine, HeaderImageInspector()), log)
        val output = processor.process(job, repository.pages(job.id)) { false }
        assertNull(output.warning)
        val folder = downloads.resolve(output.path)
        val png = folder.resolve("000001__000001.png")
        assertEquals("png" to (8 to 24), ImageHeaders.detect(Files.readAllBytes(png)) to ImageHeaders.dimensions(Files.readAllBytes(png)))
        // Opaque red on top, fully transparent below: the alpha is kept, nothing flattened on white.
        assertEquals(listOf(255.0, 0.0, 0.0, 255.0), libvips.pixel(png, 4, 4))
        assertEquals(0.0, libvips.pixel(png, 4, 20).last())
        assertArrayEquals(jpeg, Files.readAllBytes(folder.resolve("000002__000001.jpg")))
        assertTrue(log.lines.single().contains("to PNG: 1 images converted, 0 as JPEG, 1 kept"), log.lines.single())
    }
}
