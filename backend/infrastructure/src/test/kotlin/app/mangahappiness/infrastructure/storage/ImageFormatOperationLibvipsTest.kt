package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.services.ChapterMaintenanceAdministration
import app.mangahappiness.application.services.ChapterMaintenanceService
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.application.services.ImageFormatOperation
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.infrastructure.images.LibvipsTestEnvironment
import app.mangahappiness.infrastructure.images.VipsImageEngine
import app.mangahappiness.infrastructure.json.JsonValues
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The conversion against the real libvips of [LibvipsTestEnvironment]; skipped without it, unless CI requires it. */
@WithPersistence
class ImageFormatOperationLibvipsTest {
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

    /** A run of the maintenance conversion over outputs in libvips' folder, with the database in the test folder. */
    private inner class Conversion {
        val downloads: Path = libvips.directory
        val database = PersistenceFixture(directory.resolve("business.sqlite"))
        val repository = BusinessRepositories(database)
        val store = database.bean<ChapterMaintenanceStore>()
        val log = ImageFormatOperationTest.RecordingLog()
        val service =
            ChapterMaintenanceService(
                store,
                repository,
                mapOf(
                    ChapterMaintenanceKind.IMAGE_FORMAT to
                        ImageFormatOperation(
                            repository,
                            ChapterOutputRewriter(downloads, MemoryDownloadedChapterGuard(), repository::downloaded),
                            ImageEncodingWriter(VipsImageEngine(libvips.command, downloads), HeaderImageInspector()),
                        ),
                ),
                { false },
                log,
            )

        /** Writes a folder output of [pages] (one image each, by extension) for downloaded chapter [id] and registers it. */
        fun output(
            id: String,
            pages: List<Pair<String, ByteArray>>,
        ): Path {
            val relative = "library/manga-work-12345678/chapter-c-$id"
            val output = Files.createDirectories(downloads.resolve(relative))
            val names = pages.mapIndexed { index, (extension, _) -> "%06d__000001.%s".format(index + 1, extension) }
            names.zip(pages).forEach { (name, page) -> Files.write(output.resolve(name), page.second) }
            Files.write(
                output.resolve("manifest.json"),
                JsonValues
                    .encode(
                        mapOf(
                            "version" to 1,
                            "downloadId" to id,
                            "sourcePageCount" to pages.size,
                            "outputFileCount" to pages.size,
                            "options" to mapOf("saveAsCbz" to false, "splitTallImages" to false, "splitTargetHeightPx" to 4096),
                            "sourceChecksums" to pages.map { DownloadedOutputs.sha256(it.second) },
                            "files" to
                                names.zip(pages).mapIndexed { index, (name, page) ->
                                    mapOf(
                                        "page" to index,
                                        "part" to 0,
                                        "name" to name,
                                        "bytes" to page.second.size,
                                        "checksum" to DownloadedOutputs.sha256(page.second),
                                    )
                                },
                            "warnings" to emptyList<String>(),
                        ),
                    ).toByteArray(),
            )
            repository.register(DownloadedOutputs.chapter(id, relative).copy(fileCount = pages.size))
            return output
        }

        fun convert(
            format: String,
            quality: Int,
        ) {
            ChapterMaintenanceAdministration(store, service).startImageFormat(format, quality, emptyList(), null)
            service.runActive { false }
        }
    }

    @Test
    fun `Transparent PNG to JPEG - same size, transparent areas white`() {
        val conversion = Conversion()
        val png = Files.readAllBytes(Path.of(checkNotNull(javaClass.classLoader.getResource("images/transparent.png")).toURI()))
        val output = conversion.output("transparent", listOf("png" to png))
        conversion.convert("JPEG", 80)

        assertEquals(1, conversion.store.current(ChapterMaintenanceKind.IMAGE_FORMAT)?.converted)
        val converted = output.resolve("000001__000001.jpg")
        assertTrue(Files.isRegularFile(converted))
        val head = Files.readAllBytes(converted)
        assertEquals("jpg", ImageHeaders.detect(head))
        assertEquals(8 to 24, ImageHeaders.dimensions(head))
        val pixel = libvips.pixel(converted, 4, 12)
        assertEquals(3, pixel.size, "three bands, no alpha")
        assertTrue(pixel.all { it >= 250 }, "white background: $pixel")
        assertEquals(
            Files.size(converted) + Files.size(output.resolve("manifest.json")),
            conversion.repository.downloaded("transparent")?.bytes,
        )
    }

    @Test
    fun `Tall PNG page in a WebP run - written as JPEG by libvips, the other page in WebP`() {
        val conversion = Conversion()
        val tall = TestImages.bands(800, 20_000, listOf(0xff0000, 0x00ff00))
        val output = conversion.output("tall", listOf("png" to TestImages.png(40, 60, 0x123456), "png" to tall))
        conversion.convert("WEBP", 100)

        val run = checkNotNull(conversion.store.current(ChapterMaintenanceKind.IMAGE_FORMAT))
        assertEquals(listOf(1, 0, 0), listOf(run.converted, run.already, run.failed))
        val first = Files.readAllBytes(output.resolve("000001__000001.webp"))
        assertEquals("webp", ImageHeaders.detect(first))
        assertEquals(40 to 60, ImageHeaders.dimensions(first))
        val page = output.resolve("000002__000001.jpg")
        val head = Files.readAllBytes(page)
        assertEquals("jpg", ImageHeaders.detect(head))
        assertEquals(800 to 20_000, ImageHeaders.dimensions(head))
        assertTrue(libvips.pixel(page, 400, 19_000).let { it[1] > 200 && it[0] < 60 }, "the bottom band stays green")
        assertTrue(conversion.log.of("WARN").isEmpty(), conversion.log.records.toString())
        assertTrue("to WEBP: 1 images converted, 1 as JPEG, 0 kept" in conversion.log.of("INFO").single())
    }
}
