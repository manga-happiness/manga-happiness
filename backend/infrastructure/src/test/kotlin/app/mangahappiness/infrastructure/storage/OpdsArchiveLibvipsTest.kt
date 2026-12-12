package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ArchiveImage
import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionRuleEntry
import app.mangahappiness.application.models.RealTimeConversionSettings
import app.mangahappiness.application.models.RealTimeImageSource
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.application.services.RealTimeImageConversion
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.infrastructure.images.LibvipsTestEnvironment
import app.mangahappiness.infrastructure.images.VipsImageEngine
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream

/**
 * A whole chapter delivered by OPDS from a folder of WebP pages under a JPEG rule for OPDS, written
 * by the single CBZ writer with the pages the real libvips of [LibvipsTestEnvironment] converts;
 * skipped without it, unless CI requires it.
 */
class OpdsArchiveLibvipsTest {
    private lateinit var libvips: LibvipsTestEnvironment

    @BeforeEach
    fun setUp() {
        libvips = LibvipsTestEnvironment.open()
    }

    @AfterEach
    fun tearDown() {
        if (::libvips.isInitialized) libvips.close()
    }

    /** The saved rules: one WebP to JPEG rule for OPDS. */
    private class Rules : RealTimeConversionStore {
        private val rule =
            RealTimeConversionRule(
                true,
                setOf(ImageConsumer.OPDS),
                ImageOriginScope.ALL,
                RealTimeConversionTarget.Convert(ImageConversionTarget(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP))),
            )

        override fun settings() = RealTimeConversionSettings(1, 2, listOf(RealTimeConversionRuleEntry("rule-0", 1, rule)))

        override fun replace(
            expectedRevision: Long,
            rules: List<RealTimeConversionRuleEdit>,
            slots: Int,
            convertOpdsArchives: Boolean?,
        ): RealTimeConversionSettings = error("OPDS never saves rules")
    }

    @Test
    fun `a folder of WebP pages becomes a CBZ of JPEG pages of the same size, leaving no file`() {
        val downloads = libvips.directory
        val pages = listOf("static.webp", "transparent.webp").map { name -> resource(name) }
        val sizes = pages.map { checkNotNull(ImageHeaders.dimensions(it)) }
        val relative = DownloadedOutputs(downloads).write("download-1", cbz = false, pages = pages.map { "webp" to it })
        val chapter = DownloadedOutputs.chapter("download-1", relative, "chapter-1")
        val conversions = downloads.resolve("conversions")
        val conversion =
            RealTimeImageConversion(
                Rules(),
                ImageEncodingWriter(VipsImageEngine(libvips.command, downloads), HeaderImageInspector()),
                HeaderImageInspector(),
                LocalRealTimeConversionFiles(conversions).also { it.prepare() },
                RecordingWorkLog(),
            )
        val outputs = LocalChapterOutputReader(downloads)
        val images = checkNotNull(outputs.images(chapter))
        assertEquals(
            listOf("image/jpeg", "image/jpeg"),
            images.map { image ->
                conversion.announce(ImageConsumer.OPDS, RealTimeImageSource.Downloaded(image) { null }).contentType
            },
        )

        val written = ByteArrayOutputStream()
        outputs.write(
            chapter,
            written,
            { false },
            images.indices.asSequence().map { index ->
                val source = RealTimeImageSource.Downloaded(images[index]) { outputs.open(chapter, index) }
                ArchiveImage("%06d__000001.jpg".format(index + 1)) { checkNotNull(conversion.serve(ImageConsumer.OPDS, source)).input }
            },
        )
        val entries =
            ZipInputStream(ByteArrayInputStream(written.toByteArray())).use { input ->
                generateSequence { input.nextEntry }.map { it.name to input.readAllBytes() }.toList()
            }
        assertEquals(listOf("000001__000001.jpg", "000002__000001.jpg"), entries.map { it.first })
        entries.forEachIndexed { index, (_, bytes) ->
            assertEquals("jpg" to sizes[index], ImageHeaders.detect(bytes) to ImageHeaders.dimensions(bytes))
        }
        assertEquals(emptyList<Path>(), Files.list(conversions).use { it.toList() }, "no conversion file is left")
        pages.forEachIndexed { index, bytes ->
            assertArrayEquals(
                bytes,
                checkNotNull(outputs.open(chapter, index)).input.use { it.readAllBytes() },
                "the stored pages are untouched",
            )
        }
    }

    private fun resource(name: String): ByteArray = javaClass.getResourceAsStream("/images/$name")!!.use { it.readBytes() }
}
