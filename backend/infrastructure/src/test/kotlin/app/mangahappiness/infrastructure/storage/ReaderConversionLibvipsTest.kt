package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionRuleEntry
import app.mangahappiness.application.models.RealTimeConversionSettings
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.application.services.ReaderService
import app.mangahappiness.application.services.RealTimeImageConversion
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.infrastructure.images.LibvipsTestEnvironment
import app.mangahappiness.infrastructure.images.VipsImageEngine
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path

/**
 * The web reader over a downloaded CBZ chapter with a real-time rule, converting with the real
 * libvips of [LibvipsTestEnvironment]; skipped without it, unless CI requires it.
 */
@WithPersistence
class ReaderConversionLibvipsTest {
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

    /** The saved rules: one WebP to JPEG rule for the web reader. */
    private class Rules : RealTimeConversionStore {
        private val rule =
            RealTimeConversionRule(
                true,
                setOf(ImageConsumer.WEB_READER),
                ImageOriginScope.ALL,
                RealTimeConversionTarget.Convert(ImageConversionTarget(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP))),
            )

        override fun settings() = RealTimeConversionSettings(1, 2, listOf(RealTimeConversionRuleEntry("rule-0", 1, rule)))

        override fun replace(
            expectedRevision: Long,
            rules: List<RealTimeConversionRuleEdit>,
            slots: Int,
            convertOpdsArchives: Boolean?,
        ): RealTimeConversionSettings = error("The reader never saves rules")
    }

    @Test
    fun `a CBZ chapter of WebP pages read with a JPEG rule is listed and served as JPEG of the same size, leaving no file`() {
        // The outputs and the conversion folder live in libvips' folder, which the engine can read.
        val downloads = libvips.directory
        val pages = listOf("static.webp", "transparent.webp").map { name -> resource(name) }
        val sizes = pages.map { checkNotNull(ImageHeaders.dimensions(it)) }
        val relative = DownloadedOutputs(downloads).write("download-1", cbz = true, pages = pages.map { "webp" to it })
        val stored = Files.readAllBytes(downloads.resolve(relative))

        val database = PersistenceFixture(directory.resolve("business.sqlite"))
        val repositories = BusinessRepositories(database)
        repositories.register(DownloadedOutputs.chapter("download-1", relative, "chapter-1"))
        val library = libraryRepository(database)
        val runtime = unusedRuntime()
        val sources =
            SourceService(
                runtime,
                repositories,
                MemoryTransientCatalog(),
                repositories,
                library = library,
                cacheSettings = repositories,
                installations = SourceRepositories(database),
            )
        val conversions = downloads.resolve("conversions")
        val engine = VipsImageEngine(libvips.command, downloads)
        val conversion =
            RealTimeImageConversion(
                Rules(),
                ImageEncodingWriter(engine, HeaderImageInspector()),
                HeaderImageInspector(),
                LocalRealTimeConversionFiles(conversions).also { it.prepare() },
                RecordingWorkLog(),
            )
        val reader =
            ReaderService(
                repositories,
                repositories,
                LocalChapterOutputReader(downloads),
                MemoryReadingStore(),
                sources,
                runtime,
                library,
                repositories,
                conversion = conversion,
            )

        val opened = reader.open("ana", "source", "manga", "chapter-1", UserRole.CURATOR)
        assertEquals(listOf("image/jpeg", "image/jpeg"), opened.images.map { it.contentType })
        assertEquals(sizes, opened.images.map { it.width to it.height })
        for (index in pages.indices) {
            reader.image("ana", opened.readingId, index, UserRole.CURATOR).use { image ->
                assertEquals("image/jpeg", image.contentType)
                assertEquals("jpeg90", image.encodingToken)
                assertEquals(DownloadedOutputs.sha256(pages[index]), image.checksum)
                val bytes = image.input.readAllBytes()
                assertEquals(image.contentLength, bytes.size.toLong())
                assertEquals("jpg" to sizes[index], ImageHeaders.detect(bytes) to ImageHeaders.dimensions(bytes))
            }
        }
        assertEquals(emptyList<Path>(), Files.list(conversions).use { it.toList() }, "no conversion file is left")
        assertArrayEquals(stored, Files.readAllBytes(downloads.resolve(relative)), "the stored chapter is untouched")
    }

    private fun resource(name: String): ByteArray = javaClass.getResourceAsStream("/images/$name")!!.use { it.readBytes() }

    /** A runtime the downloaded reading never calls. */
    private fun unusedRuntime(): SourceRuntime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
            error("A downloaded reading never calls the runtime: ${method.name}")
        } as SourceRuntime
}
