package app.mangahappiness.domain

import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.services.ImageEncodingBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ImageEncodingRulesTest {
    private fun all(encoding: ImageEncoding) = ImageConversionTarget.allSources(encoding)

    private fun writeAs(
        actual: ImageFormat,
        width: Int,
        height: Int,
        target: ImageEncoding,
        animated: Boolean = false,
    ) = ImageEncodingBusinessService.writeAs(actual, animated, width, height, all(target))

    private fun partEncoding(
        target: ImageEncoding,
        width: Int,
        height: Int,
        actual: ImageFormat = ImageFormat.PNG,
    ) = ImageEncodingBusinessService.partEncoding(actual, all(target), width, height)

    @Test
    fun `an image changes only when it is static and its real format differs from the target`() {
        val jpeg = ImageEncoding.Jpeg(80)
        val webp = ImageEncoding.Webp(80)

        fun writeAs(
            format: ImageFormat,
            target: ImageEncoding,
            animated: Boolean = false,
        ) = writeAs(format, 800, 1200, target, animated)
        // Same format: never written again.
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.JPEG, jpeg))
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.WEBP, webp))
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.PNG, ImageEncoding.Png))
        // A different format changes, whatever the source format.
        for (format in ImageFormat.entries.filter { it != ImageFormat.WEBP }) {
            assertEquals(webp, writeAs(format, webp), format.name)
        }
        for (format in ImageFormat.entries.filter { it != ImageFormat.PNG }) {
            assertEquals(ImageEncoding.Png, writeAs(format, ImageEncoding.Png), format.name)
        }
        assertEquals(jpeg, writeAs(ImageFormat.PNG, jpeg))
        assertEquals(jpeg, writeAs(ImageFormat.AVIF, jpeg))
        // Animated images are never converted.
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.GIF, jpeg, animated = true))
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.WEBP, jpeg, animated = true))
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.PNG, webp, animated = true))
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.WEBP, ImageEncoding.Png, animated = true))
        // Keep never changes anything.
        for (format in ImageFormat.entries) {
            assertEquals(ImageEncoding.Keep, writeAs(format, ImageEncoding.Keep), format.name)
        }
    }

    @Test
    fun `an image whose format is outside the filter is kept`() {
        val onlyWebpAndAvif = setOf(ImageFormat.WEBP, ImageFormat.AVIF)
        val jpeg = ImageConversionTarget(ImageEncoding.Jpeg(90), onlyWebpAndAvif)
        // Format outside the filter: a PNG page for JPEG stays as it is.
        assertEquals(ImageEncoding.Keep, ImageEncodingBusinessService.writeAs(ImageFormat.PNG, false, 800, 1200, jpeg))
        assertEquals(ImageEncoding.Keep, ImageEncodingBusinessService.writeAs(ImageFormat.GIF, false, 800, 1200, jpeg))
        // Formats in the filter are converted as before.
        assertEquals(ImageEncoding.Jpeg(90), ImageEncodingBusinessService.writeAs(ImageFormat.WEBP, false, 800, 1200, jpeg))
        assertEquals(ImageEncoding.Jpeg(90), ImageEncodingBusinessService.writeAs(ImageFormat.AVIF, false, 800, 1200, jpeg))
        val png = ImageConversionTarget(ImageEncoding.Png, setOf(ImageFormat.WEBP))
        assertEquals(ImageEncoding.Png, ImageEncodingBusinessService.writeAs(ImageFormat.WEBP, false, 800, 1200, png))
        assertEquals(ImageEncoding.Keep, ImageEncodingBusinessService.writeAs(ImageFormat.JPEG, false, 800, 1200, png))
        // Outside the filter wins over the WebP size rule.
        val webp = ImageConversionTarget(ImageEncoding.Webp(90), setOf(ImageFormat.AVIF))
        assertEquals(ImageEncoding.Keep, ImageEncodingBusinessService.writeAs(ImageFormat.PNG, false, 800, 20_000, webp))
        assertEquals(ImageEncoding.Jpeg(90), ImageEncodingBusinessService.writeAs(ImageFormat.AVIF, false, 800, 20_000, webp))
    }

    @Test
    fun `an image too large for WebP is written as JPEG at the target quality, or kept when it already is a JPEG`() {
        val webp = ImageEncoding.Webp(90)
        // A tall PNG page (800 x 20000) for WebP: JPEG with the target's quality.
        assertEquals(ImageEncoding.Jpeg(90), writeAs(ImageFormat.PNG, 800, 20_000, webp))
        // The width counts as much as the height.
        assertEquals(ImageEncoding.Jpeg(90), writeAs(ImageFormat.AVIF, 20_000, 800, webp))
        // A tall JPEG page for WebP: kept as it is.
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.JPEG, 800, 20_000, webp))
        // Larger than a JPEG holds (800 x 70000): kept in its own format, whatever the target.
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.PNG, 800, 70_000, webp))
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.PNG, 800, 70_000, ImageEncoding.Jpeg(90)))
        // A tall page for JPEG is a JPEG like any other.
        assertEquals(ImageEncoding.Jpeg(90), writeAs(ImageFormat.PNG, 800, 20_000, ImageEncoding.Jpeg(90)))
        // Animated or already WebP: kept, whatever the size.
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.GIF, 800, 20_000, webp, animated = true))
    }

    @Test
    fun `PNG has no size rule that sends an image to JPEG, only the JPEG limit keeps it`() {
        // Tall WebP page to PNG (800 x 16000): PNG.
        assertEquals(ImageEncoding.Png, writeAs(ImageFormat.WEBP, 800, 16_000, ImageEncoding.Png))
        // Above the WebP limit too: still PNG, never JPEG.
        assertEquals(ImageEncoding.Png, writeAs(ImageFormat.AVIF, 800, 20_000, ImageEncoding.Png))
        assertEquals(ImageEncoding.Png, writeAs(ImageFormat.JPEG, 800, 65_535, ImageEncoding.Png))
        // Larger than a JPEG holds (800 x 70000): kept.
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.WEBP, 800, 70_000, ImageEncoding.Png))
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.JPEG, 65_536, 10, ImageEncoding.Png))
    }

    @Test
    fun `the exact limits - 16383 is written as WebP, 16384 is not, 65535 fits a JPEG, 65536 does not`() {
        val webp = ImageEncoding.Webp(100)
        val limit = ImageEncodingBusinessService.WEBP_MAX_SIDE
        assertEquals(16_383, limit)
        assertEquals(65_535, ImageEncodingBusinessService.JPEG_MAX_SIDE)
        assertEquals(webp, writeAs(ImageFormat.PNG, 800, 16_383, webp))
        assertEquals(webp, writeAs(ImageFormat.PNG, 16_383, 16_383, webp))
        assertEquals(ImageEncoding.Jpeg(100), writeAs(ImageFormat.PNG, 800, 16_384, webp))
        assertEquals(ImageEncoding.Jpeg(100), writeAs(ImageFormat.PNG, 800, 65_535, webp))
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.PNG, 800, 65_536, webp))
        assertEquals(ImageEncoding.Jpeg(70), writeAs(ImageFormat.PNG, 65_535, 10, ImageEncoding.Jpeg(70)))
        assertEquals(ImageEncoding.Keep, writeAs(ImageFormat.PNG, 65_536, 10, ImageEncoding.Jpeg(70)))
    }

    @Test
    fun `whenever a static 1 x 1 image is kept, every animation and size of it is kept, for every target and filter`() {
        val encodings = listOf(ImageEncoding.Keep, ImageEncoding.Jpeg(80), ImageEncoding.Webp(80), ImageEncoding.Png)
        // Every filter: each subset of the formats (the empty one only for Keep).
        val filters =
            (0 until (1 shl ImageFormat.entries.size)).map { mask ->
                ImageFormat.entries.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()
            }
        val sizes = listOf(1 to 1, 800 to 1200, 800 to 16_384, 20_000 to 800, 800 to 65_535, 800 to 70_000)
        for (encoding in encodings) {
            for (sources in filters) {
                if (encoding != ImageEncoding.Keep && sources.isEmpty()) continue
                val target = ImageConversionTarget(encoding, sources)
                for (actual in ImageFormat.entries) {
                    if (ImageEncodingBusinessService.writeAs(actual, false, 1, 1, target) != ImageEncoding.Keep) continue
                    for (animated in listOf(false, true)) {
                        for ((width, height) in sizes) {
                            assertEquals(
                                ImageEncoding.Keep,
                                ImageEncodingBusinessService.writeAs(actual, animated, width, height, target),
                                "$actual $animated ${width}x$height for $target",
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `a split part is JPEG 100 without conversion, the target when it fits, JPEG at the target quality otherwise`() {
        assertEquals(ImageEncoding.Jpeg(100), partEncoding(ImageEncoding.Keep, 1000, 4096))
        assertEquals(ImageEncoding.Jpeg(100), partEncoding(ImageEncoding.Keep, 800, 20_000))
        assertEquals(ImageEncoding.Webp(90), partEncoding(ImageEncoding.Webp(90), 1000, 4096))
        assertEquals(ImageEncoding.Webp(90), partEncoding(ImageEncoding.Webp(90), 800, 16_383))
        assertEquals(ImageEncoding.Jpeg(90), partEncoding(ImageEncoding.Webp(90), 800, 16_384))
        assertEquals(ImageEncoding.Jpeg(90), partEncoding(ImageEncoding.Webp(90), 800, 20_000))
        assertEquals(ImageEncoding.Jpeg(75), partEncoding(ImageEncoding.Jpeg(75), 800, 20_000))
        // PNG parts: PNG, at any size.
        assertEquals(ImageEncoding.Png, partEncoding(ImageEncoding.Png, 1000, 4096, ImageFormat.WEBP))
        assertEquals(ImageEncoding.Png, partEncoding(ImageEncoding.Png, 800, 20_000, ImageFormat.WEBP))
        // A part of a page already in the target format is still written in it: a part has no format.
        assertEquals(ImageEncoding.Png, partEncoding(ImageEncoding.Png, 1000, 4096, ImageFormat.PNG))
    }

    @Test
    fun `a part of a page outside the filter is JPEG 100, as without conversion`() {
        val onlyAvif = setOf(ImageFormat.AVIF)
        for (encoding in listOf(ImageEncoding.Webp(90), ImageEncoding.Jpeg(75), ImageEncoding.Png)) {
            val target = ImageConversionTarget(encoding, onlyAvif)
            assertEquals(
                ImageEncoding.Jpeg(100),
                ImageEncodingBusinessService.partEncoding(ImageFormat.PNG, target, 800, 4000),
                "$encoding",
            )
            assertEquals(
                ImageEncoding.Jpeg(100),
                ImageEncodingBusinessService.partEncoding(ImageFormat.PNG, target, 800, 20_000),
                "$encoding",
            )
        }
        val webp = ImageConversionTarget(ImageEncoding.Webp(90), onlyAvif)
        assertEquals(ImageEncoding.Webp(90), ImageEncodingBusinessService.partEncoding(ImageFormat.AVIF, webp, 800, 4000))
    }

    @Test
    fun `the JPEG fallback keeps the target quality, or 100 without conversion or with PNG`() {
        assertEquals(ImageEncoding.Jpeg(100), ImageEncodingBusinessService.jpegFallback(ImageEncoding.Keep))
        assertEquals(ImageEncoding.Jpeg(60), ImageEncodingBusinessService.jpegFallback(ImageEncoding.Webp(60)))
        assertEquals(ImageEncoding.Jpeg(85), ImageEncodingBusinessService.jpegFallback(ImageEncoding.Jpeg(85)))
        assertEquals(ImageEncoding.Jpeg(100), ImageEncodingBusinessService.jpegFallback(ImageEncoding.Png))
    }

    @Test
    fun `quality is an integer from 1 to 100`() {
        assertEquals(1, ImageEncoding.Jpeg(1).quality)
        assertEquals(100, ImageEncoding.Webp(100).quality)
        for (quality in listOf(0, 101, -1, Int.MAX_VALUE)) {
            val jpeg = assertThrows<ImageEncodingRuleViolation> { ImageEncoding.Jpeg(quality) }
            assertEquals(ImageEncodingRuleViolation.INVALID_QUALITY, jpeg.code)
            val webp = assertThrows<ImageEncodingRuleViolation> { ImageEncoding.Webp(quality) }
            assertEquals(ImageEncodingRuleViolation.INVALID_QUALITY, webp.code)
        }
    }

    @Test
    fun `PNG is written without a quality, JPEG and WebP need one`() {
        assertEquals(ImageEncoding.Png, ImageEncoding.of(ImageFormat.PNG, null))
        assertEquals(ImageEncoding.Jpeg(90), ImageEncoding.of(ImageFormat.JPEG, 90))
        assertEquals(ImageEncoding.Webp(80), ImageEncoding.of(ImageFormat.WEBP, 80))
        val refused =
            listOf(
                { ImageEncoding.of(ImageFormat.PNG, 80) },
                { ImageEncoding.of(ImageFormat.PNG, 100) },
                { ImageEncoding.of(ImageFormat.JPEG, null) },
                { ImageEncoding.of(ImageFormat.WEBP, null) },
            )
        for (attempt in refused) {
            assertEquals(ImageEncodingRuleViolation.INVALID_QUALITY, assertThrows<ImageEncodingRuleViolation> { attempt() }.code)
        }
        for (format in listOf(ImageFormat.GIF, ImageFormat.AVIF)) {
            for (quality in listOf(null, 80)) {
                assertEquals(
                    ImageEncodingRuleViolation.INVALID_FORMAT,
                    assertThrows<ImageEncodingRuleViolation> { ImageEncoding.of(format, quality) }.code,
                    "$format $quality",
                )
            }
        }
    }

    @Test
    fun `a conversion needs a non-empty filter, keeping does not`() {
        for (encoding in listOf(ImageEncoding.Jpeg(90), ImageEncoding.Webp(90), ImageEncoding.Png)) {
            val empty = assertThrows<ImageEncodingRuleViolation> { ImageConversionTarget(encoding, emptySet()) }
            assertEquals(ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS, empty.code, "$encoding")
        }
        assertEquals(emptySet<ImageFormat>(), ImageConversionTarget(ImageEncoding.Keep, emptySet()).sources)
        assertEquals(setOf(ImageFormat.GIF), ImageConversionTarget(ImageEncoding.Png, setOf(ImageFormat.GIF)).sources)
        val all = ImageConversionTarget.allSources(ImageEncoding.Webp(80))
        assertEquals(ImageFormat.entries.toSet(), all.sources)
        assertEquals(ImageConversionTarget.ALL_SOURCE_FORMATS, all.sources)
    }

    @Test
    fun `the filter's canonical text is sorted and comma-separated, and reads back to the same filter`() {
        assertEquals("AVIF,GIF,JPEG,PNG,WEBP", ImageConversionTarget.sourcesText(ImageConversionTarget.ALL_SOURCE_FORMATS))
        assertEquals("AVIF,WEBP", ImageConversionTarget.sourcesText(linkedSetOf(ImageFormat.WEBP, ImageFormat.AVIF)))
        assertEquals("PNG", ImageConversionTarget.sourcesText(setOf(ImageFormat.PNG)))
        assertEquals("", ImageConversionTarget.sourcesText(emptySet()))
        // Every filter makes the round trip, and its text is the same whatever the order it was built in.
        for (mask in 0 until (1 shl ImageFormat.entries.size)) {
            val sources = ImageFormat.entries.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()
            val text = ImageConversionTarget.sourcesText(sources)
            assertEquals(sources, ImageConversionTarget.parseSources(text), text)
            assertEquals(text, ImageConversionTarget.sourcesText(sources.reversed().toSet()))
        }
        // Another order reads as the same filter.
        assertEquals(setOf(ImageFormat.JPEG, ImageFormat.WEBP), ImageConversionTarget.parseSources("WEBP,JPEG"))
        for (invalid in listOf("BMP", "jpeg", "JPEG,", ",JPEG", "JPEG,,WEBP", "JPEG, WEBP", "JPEG,JPEG", " ")) {
            val refused = assertThrows<ImageEncodingRuleViolation> { ImageConversionTarget.parseSources(invalid) }
            assertEquals(ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS, refused.code, "'$invalid'")
        }
    }

    @Test
    fun `a filter listed by a request reads its exact format names, in any order, and lists them back in canonical order`() {
        assertEquals(setOf(ImageFormat.WEBP, ImageFormat.AVIF), ImageConversionTarget.sourcesOf(listOf("WEBP", "AVIF")))
        assertEquals(emptySet<ImageFormat>(), ImageConversionTarget.sourcesOf(emptyList()))
        assertEquals(ImageConversionTarget.ALL_SOURCE_FORMATS, ImageConversionTarget.sourcesOf(ImageFormat.entries.map { it.name }))
        for (invalid in listOf(listOf("BMP"), listOf("webp"), listOf(""), listOf("JPEG", "JPEG"), listOf("JPEG,WEBP"))) {
            val refused = assertThrows<ImageEncodingRuleViolation> { ImageConversionTarget.sourcesOf(invalid) }
            assertEquals(ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS, refused.code, "$invalid")
        }
        assertEquals(
            listOf("AVIF", "GIF", "JPEG", "PNG", "WEBP"),
            ImageConversionTarget.sourceNames(ImageConversionTarget.ALL_SOURCE_FORMATS),
        )
        assertEquals(listOf("AVIF", "WEBP"), ImageConversionTarget.sourceNames(linkedSetOf(ImageFormat.WEBP, ImageFormat.AVIF)))
    }

    @Test
    fun `formats are named by their output extension`() {
        assertEquals(ImageFormat.JPEG, ImageEncoding.Jpeg(80).format)
        assertEquals(ImageFormat.WEBP, ImageEncoding.Webp(80).format)
        assertEquals(ImageFormat.PNG, ImageEncoding.Png.format)
        assertNull(ImageEncoding.Keep.format)
        assertEquals("png", ImageEncoding.Png.format.extension)
        assertEquals(ImageFormat.JPEG, ImageFormat.ofExtension("jpeg"))
        assertEquals(ImageFormat.JPEG, ImageFormat.ofExtension("JPG"))
        assertEquals(ImageFormat.AVIF, ImageFormat.ofExtension("avif"))
        assertNull(ImageFormat.ofExtension("bmp"))
    }
}
