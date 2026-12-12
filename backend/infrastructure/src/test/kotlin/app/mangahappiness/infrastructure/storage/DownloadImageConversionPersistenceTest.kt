package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.source.SourceReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** How saved chapter images are converted, kept in the settings and copied into each job at admission. */
@WithPersistence
class DownloadImageConversionPersistenceTest {
    @TempDir lateinit var directory: Path

    private val path by lazy { directory.resolve("business.sqlite") }

    private fun open() = BusinessRepositories(PersistenceFixture(path).also { it.installFixtureSource("source") })

    @Test
    fun `the image conversion of the settings survives reopening the database`() {
        assertEquals(DownloadSettings(), open().settings())
        assertEquals(ImageEncoding.Keep, open().settings().imageEncoding)
        assertEquals(100, open().settings().imageQuality)
        val values =
            listOf(
                DownloadSettings(imageEncoding = ImageEncoding.Jpeg(90)),
                DownloadSettings(imageEncoding = ImageEncoding.Webp(100)),
                DownloadSettings(imageEncoding = ImageEncoding.Webp(1), saveAsCbz = false),
                // "Do not convert" keeps the chosen quality.
                DownloadSettings(imageEncoding = ImageEncoding.Keep, imageQuality = 70),
                // PNG keeps the chosen quality too, and has none of its own.
                DownloadSettings(imageEncoding = ImageEncoding.Png, imageQuality = 85),
                DownloadSettings(imageEncoding = ImageEncoding.Png, imageSourceFormats = setOf(ImageFormat.WEBP, ImageFormat.AVIF)),
                // Choice survives restart: JPEG 90 converting only from WebP and AVIF.
                DownloadSettings(imageEncoding = ImageEncoding.Jpeg(90), imageSourceFormats = setOf(ImageFormat.WEBP, ImageFormat.AVIF)),
                DownloadSettings(imageEncoding = ImageEncoding.Webp(80), imageSourceFormats = setOf(ImageFormat.GIF)),
                // "Do not convert" keeps the chosen filter, an empty one included.
                DownloadSettings(imageQuality = 40, imageSourceFormats = setOf(ImageFormat.PNG)),
                DownloadSettings(imageSourceFormats = emptySet()),
                DownloadSettings(),
            )
        for (settings in values) {
            open().saveSettings(settings)
            assertEquals(settings, open().settings())
        }
    }

    @Test
    fun `Conversion changed while a job waits in the queue`() {
        val repository = open()
        repository.saveSettings(DownloadSettings(imageEncoding = ImageEncoding.Webp(100)))

        fun reference(id: String) = SourceReference("source", id, """{"id":"$id"}""")
        val job =
            DownloadService(repository, repository, repository)
                .submit(Manga(reference("manga"), "Title"), listOf(Chapter(reference("one"), "manga", "one")), sourceRevision = "fixture-a")
                .single()
        assertEquals(ImageEncoding.Webp(100), job.options.imageEncoding)

        repository.saveSettings(DownloadSettings(imageEncoding = ImageEncoding.Jpeg(80)))
        val reopened = open()
        assertEquals(ImageEncoding.Jpeg(80), reopened.settings().imageEncoding)
        val queued = checkNotNull(reopened.job(job.id))
        assertEquals(ImageEncoding.Webp(100), queued.options.imageEncoding)
        assertEquals(job, queued)

        // A whole-row update keeps it too.
        assertTrue(reopened.updateJob(queued.copy(warning = "kept")))
        assertEquals(ImageEncoding.Webp(100), checkNotNull(open().job(job.id)).options.imageEncoding)
    }

    @Test
    fun `an admitted job keeps its PNG conversion and filter when the settings change`() {
        val repository = open()
        val onlyWebp = setOf(ImageFormat.WEBP)
        repository.saveSettings(DownloadSettings(imageEncoding = ImageEncoding.Png, imageSourceFormats = onlyWebp))

        fun reference(id: String) = SourceReference("source", id, """{"id":"$id"}""")
        val jobs =
            DownloadService(repository, repository, repository)
                .submit(Manga(reference("manga"), "Title"), listOf(Chapter(reference("one"), "manga", "one")), sourceRevision = "fixture-a")
        val job = jobs.single()
        assertEquals(ImageConversionTarget(ImageEncoding.Png, onlyWebp), job.options.imageTarget)

        repository.saveSettings(DownloadSettings(imageEncoding = ImageEncoding.Jpeg(70), imageSourceFormats = setOf(ImageFormat.AVIF)))
        val reopened = open()
        val queued = checkNotNull(reopened.job(job.id))
        assertEquals(job, queued)
        assertEquals(ImageConversionTarget(ImageEncoding.Png, onlyWebp), queued.options.imageTarget)
        assertTrue(reopened.updateJob(queued.copy(warning = "kept")))
        assertEquals(ImageConversionTarget(ImageEncoding.Png, onlyWebp), checkNotNull(open().job(job.id)).options.imageTarget)

        // Without a conversion the job keeps no filter, whatever the settings keep for the screen.
        reopened.saveSettings(DownloadSettings(imageSourceFormats = setOf(ImageFormat.GIF)))
        val unconverted =
            DownloadService(reopened, reopened, reopened)
                .submit(Manga(reference("manga"), "Title"), listOf(Chapter(reference("two"), "manga", "two")), sourceRevision = "fixture-a")
                .single()
        assertEquals(ImageConversionTarget.allSources(ImageEncoding.Keep), checkNotNull(open().job(unconverted.id)).options.imageTarget)
    }
}
