package app.mangahappiness.domain

import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class DownloadSettingsTest {
    @Test
    fun `Default values - images are not converted and the stored quality is 100`() {
        val settings = DownloadSettings()
        assertEquals(ImageEncoding.Keep, settings.imageEncoding)
        assertEquals(100, settings.imageQuality)
        assertEquals(OutputOptions(saveAsCbz = true, splitTallImages = true, splitTargetHeightPx = 4096), settings.outputOptions())
        assertEquals(ImageEncoding.Keep, settings.outputOptions().imageEncoding)
        assertEquals(ImageConversionTarget.ALL_SOURCE_FORMATS, settings.imageSourceFormats)
    }

    @Test
    fun `the job options carry the conversion and the quality follows the encoding`() {
        val settings = DownloadSettings(saveAsCbz = false, imageEncoding = ImageEncoding.Webp(90))
        assertEquals(90, settings.imageQuality)
        assertEquals(OutputOptions(false, true, 4096, ImageEncoding.Webp(90)), settings.outputOptions())
        // Not converting keeps the quality chosen for the interface.
        val kept = settings.copy(imageEncoding = ImageEncoding.Keep)
        assertEquals(90, kept.imageQuality)
        assertEquals(ImageEncoding.Keep, kept.outputOptions().imageEncoding)
        assertEquals(ImageEncoding.Jpeg(80), DownloadSettings(imageEncoding = ImageEncoding.Jpeg(80), imageQuality = 80).imageEncoding)
    }

    @Test
    fun `Quality out of range - refused by the image encoding rule`() {
        for (quality in listOf(0, 101, -5)) {
            val failure = assertThrows<ImageEncodingRuleViolation> { DownloadSettings(imageQuality = quality) }
            assertEquals(ImageEncodingRuleViolation.INVALID_QUALITY, failure.code)
        }
        // An encoding whose quality is not the stored one is refused too.
        val mismatch =
            assertThrows<ImageEncodingRuleViolation> { DownloadSettings(imageEncoding = ImageEncoding.Jpeg(80), imageQuality = 90) }
        assertEquals(ImageEncodingRuleViolation.INVALID_QUALITY, mismatch.code)
    }

    @Test
    fun `PNG keeps the stored quality for the interface and writes without one`() {
        val settings = DownloadSettings(imageEncoding = ImageEncoding.Png, imageQuality = 70)
        assertEquals(70, settings.imageQuality)
        assertEquals(ImageEncoding.Png, settings.outputOptions().imageEncoding)
        assertEquals(100, DownloadSettings(imageEncoding = ImageEncoding.Png).imageQuality)
    }

    @Test
    fun `the filter goes to the job only with a conversion, and a conversion never has an empty one`() {
        val onlyWebpAndAvif = setOf(ImageFormat.WEBP, ImageFormat.AVIF)
        val settings = DownloadSettings(imageEncoding = ImageEncoding.Jpeg(90), imageSourceFormats = onlyWebpAndAvif)
        assertEquals(OutputOptions(true, true, 4096, ImageEncoding.Jpeg(90), onlyWebpAndAvif), settings.outputOptions())
        assertEquals(ImageConversionTarget(ImageEncoding.Jpeg(90), onlyWebpAndAvif), settings.outputOptions().imageTarget)
        // "Do not convert" keeps the filter for the interface, but its jobs convert nothing from any format.
        val kept = settings.copy(imageEncoding = ImageEncoding.Keep)
        assertEquals(onlyWebpAndAvif, kept.imageSourceFormats)
        assertEquals(ImageConversionTarget.ALL_SOURCE_FORMATS, kept.outputOptions().imageSourceFormats)
        assertEquals(emptySet<ImageFormat>(), DownloadSettings(imageSourceFormats = emptySet()).imageSourceFormats)
        for (encoding in listOf(ImageEncoding.Jpeg(90), ImageEncoding.Webp(90), ImageEncoding.Png)) {
            val empty =
                assertThrows<ImageEncodingRuleViolation> {
                    DownloadSettings(imageEncoding = encoding, imageQuality = 90, imageSourceFormats = emptySet())
                }
            assertEquals(ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS, empty.code, "$encoding")
        }
    }

    @Test
    fun `a job keeps a filter only when it converts, and loses both when its conversion is dropped`() {
        val options = OutputOptions(true, false, 100, ImageEncoding.Png, setOf(ImageFormat.WEBP))
        assertEquals(ImageConversionTarget(ImageEncoding.Png, setOf(ImageFormat.WEBP)), options.imageTarget)
        assertEquals(OutputOptions(true, false, 100), options.withoutConversion())
        assertThrows<IllegalArgumentException> { OutputOptions(true, false, 100, ImageEncoding.Keep, setOf(ImageFormat.WEBP)) }
        val empty = assertThrows<ImageEncodingRuleViolation> { OutputOptions(true, false, 100, ImageEncoding.Webp(80), emptySet()) }
        assertEquals(ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS, empty.code)
    }
}
