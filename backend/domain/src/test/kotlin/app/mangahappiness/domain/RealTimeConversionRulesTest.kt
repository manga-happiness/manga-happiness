package app.mangahappiness.domain

import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOrigin
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionRuleViolation
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.domain.services.RealTimeConversionBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RealTimeConversionRulesTest {
    private val everyone = ImageConsumer.entries.toSet()
    private val webp80 = RealTimeConversionTarget.Convert(ImageConversionTarget.allSources(ImageEncoding.Webp(80)))
    private val jpeg90 = RealTimeConversionTarget.Convert(ImageConversionTarget.allSources(ImageEncoding.Jpeg(90)))

    private fun rule(
        consumers: Set<ImageConsumer>,
        target: RealTimeConversionTarget,
        origin: ImageOriginScope = ImageOriginScope.ALL,
        enabled: Boolean = true,
    ) = RealTimeConversionRule(enabled, consumers, origin, target)

    private fun effective(
        rules: List<RealTimeConversionRule>,
        consumer: ImageConsumer,
        origin: ImageOrigin,
    ) = RealTimeConversionBusinessService.effective(rules, consumer, origin)

    @Test
    fun `an empty list converts nothing for any consumer and origin`() {
        for (consumer in ImageConsumer.entries) {
            for (origin in ImageOrigin.entries) assertNull(effective(emptyList(), consumer, origin))
        }
        assertEquals(emptySet<Int>(), RealTimeConversionBusinessService.unused(emptyList()))
    }

    @Test
    fun `a do-not-convert exception above a general rule serves the reading API as it is`() {
        val exception = rule(setOf(ImageConsumer.READING_API), RealTimeConversionTarget.DoNotConvert)
        val general = rule(everyone, webp80)
        val rules = listOf(exception, general)
        assertSame(exception, effective(rules, ImageConsumer.READING_API, ImageOrigin.DOWNLOADED))
        assertSame(general, effective(rules, ImageConsumer.WEB_READER, ImageOrigin.DOWNLOADED))
        assertSame(general, effective(rules, ImageConsumer.WEB_READER, ImageOrigin.ONLINE))
        assertEquals(emptySet<Int>(), RealTimeConversionBusinessService.unused(rules))
    }

    @Test
    fun `an online-only rule above a general one decides the online images`() {
        val online = rule(setOf(ImageConsumer.WEB_READER), webp80, ImageOriginScope.ONLINE_ONLY)
        val general = rule(setOf(ImageConsumer.WEB_READER), jpeg90)
        val rules = listOf(online, general)
        assertSame(online, effective(rules, ImageConsumer.WEB_READER, ImageOrigin.ONLINE))
        assertSame(general, effective(rules, ImageConsumer.WEB_READER, ImageOrigin.DOWNLOADED))
        assertNull(effective(rules, ImageConsumer.READING_API, ImageOrigin.DOWNLOADED), "the reading API is not covered")
        assertEquals(emptySet<Int>(), RealTimeConversionBusinessService.unused(rules))
    }

    @Test
    fun `an inactive rule is skipped and never reported as unused`() {
        val inactive = rule(setOf(ImageConsumer.WEB_READER), webp80, enabled = false)
        val next = rule(setOf(ImageConsumer.WEB_READER), jpeg90)
        val rules = listOf(inactive, next)
        assertSame(next, effective(rules, ImageConsumer.WEB_READER, ImageOrigin.DOWNLOADED))
        assertEquals(emptySet<Int>(), RealTimeConversionBusinessService.unused(rules))
    }

    @Test
    fun `a shadowed rule and a reading API online-only rule are unused`() {
        val general = rule(everyone, webp80)
        val shadowed = rule(setOf(ImageConsumer.WEB_READER), jpeg90)
        assertEquals(setOf(1), RealTimeConversionBusinessService.unused(listOf(general, shadowed)))

        val apiOnline = rule(setOf(ImageConsumer.READING_API), jpeg90, ImageOriginScope.ONLINE_ONLY)
        assertEquals(setOf(0), RealTimeConversionBusinessService.unused(listOf(apiOnline)))
        assertNull(effective(listOf(apiOnline), ImageConsumer.WEB_READER, ImageOrigin.ONLINE))

        // A rule is used when it decides at least one pair it covers, even if others are shadowed.
        val downloaded = rule(setOf(ImageConsumer.WEB_READER), jpeg90, ImageOriginScope.DOWNLOADED_ONLY)
        val partly = rule(setOf(ImageConsumer.WEB_READER), webp80)
        assertEquals(emptySet<Int>(), RealTimeConversionBusinessService.unused(listOf(downloaded, partly)))
        // Two identical rules: only the second is unused.
        assertEquals(setOf(1), RealTimeConversionBusinessService.unused(listOf(partly, partly)))
    }

    @Test
    fun `a rule covers only the consumers it names, so a consumer added later is never implied`() {
        val web = rule(setOf(ImageConsumer.WEB_READER), webp80)
        assertNull(effective(listOf(web), ImageConsumer.READING_API, ImageOrigin.DOWNLOADED))
        assertEquals(everyone, rule(everyone, webp80).consumers, "every existing consumer is stored explicitly")
        // A rule saved before OPDS existed names only the earlier consumers.
        val beforeOpds = rule(setOf(ImageConsumer.WEB_READER, ImageConsumer.READING_API), webp80)
        assertNull(effective(listOf(beforeOpds), ImageConsumer.OPDS, ImageOrigin.DOWNLOADED))
    }

    @Test
    fun `an OPDS online-only rule never applies and is unused`() {
        val opdsOnline = rule(setOf(ImageConsumer.OPDS), jpeg90, ImageOriginScope.ONLINE_ONLY)
        assertEquals(setOf(0), RealTimeConversionBusinessService.unused(listOf(opdsOnline)))
        val opds = rule(setOf(ImageConsumer.OPDS), jpeg90)
        assertSame(opds, effective(listOf(opds), ImageConsumer.OPDS, ImageOrigin.DOWNLOADED))
    }

    @Test
    fun `a rule without consumers is refused`() {
        val failure = assertThrows<RealTimeConversionRuleViolation> { rule(emptySet(), webp80) }
        assertEquals(RealTimeConversionRuleViolation.EMPTY_CONSUMERS, failure.code)
    }

    @Test
    fun `quality on PNG or on do-not-convert is refused, and do-not-convert has no filter`() {
        val all = ImageConversionTarget.ALL_SOURCE_FORMATS
        assertEquals(
            ImageEncodingRuleViolation.INVALID_QUALITY,
            assertThrows<ImageEncodingRuleViolation> { RealTimeConversionTarget.of(ImageFormat.PNG, 80, all) }.code,
        )
        assertEquals(
            ImageEncodingRuleViolation.INVALID_QUALITY,
            assertThrows<ImageEncodingRuleViolation> { RealTimeConversionTarget.of(null, 80, null) }.code,
        )
        assertEquals(
            ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS,
            assertThrows<ImageEncodingRuleViolation> { RealTimeConversionTarget.of(null, null, setOf(ImageFormat.WEBP)) }.code,
        )
        assertEquals(RealTimeConversionTarget.DoNotConvert, RealTimeConversionTarget.of(null, null, emptySet()))
        assertEquals(RealTimeConversionTarget.DoNotConvert, RealTimeConversionTarget.of(null, null, null))
        assertEquals(
            RealTimeConversionTarget.Convert(ImageConversionTarget(ImageEncoding.Png, setOf(ImageFormat.WEBP))),
            RealTimeConversionTarget.of(ImageFormat.PNG, null, setOf(ImageFormat.WEBP)),
        )
    }

    @Test
    fun `a converting target needs a valid quality and a non-empty filter`() {
        assertEquals(
            ImageEncodingRuleViolation.INVALID_QUALITY,
            assertThrows<ImageEncodingRuleViolation> { RealTimeConversionTarget.of(ImageFormat.WEBP, 0, setOf(ImageFormat.AVIF)) }.code,
        )
        assertEquals(
            ImageEncodingRuleViolation.INVALID_QUALITY,
            assertThrows<ImageEncodingRuleViolation> { RealTimeConversionTarget.of(ImageFormat.JPEG, null, setOf(ImageFormat.AVIF)) }.code,
        )
        assertEquals(
            ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS,
            assertThrows<ImageEncodingRuleViolation> { RealTimeConversionTarget.of(ImageFormat.JPEG, 90, emptySet()) }.code,
        )
        assertEquals(
            ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS,
            assertThrows<ImageEncodingRuleViolation> { RealTimeConversionTarget.of(ImageFormat.JPEG, 90, null) }.code,
        )
        assertEquals(
            ImageEncodingRuleViolation.INVALID_FORMAT,
            assertThrows<ImageEncodingRuleViolation> { RealTimeConversionTarget.of(ImageFormat.GIF, null, setOf(ImageFormat.WEBP)) }.code,
        )
        assertEquals(
            ImageEncodingRuleViolation.INVALID_FORMAT,
            assertThrows<ImageEncodingRuleViolation> {
                RealTimeConversionTarget.Convert(ImageConversionTarget.allSources(ImageEncoding.Keep))
            }.code,
        )
    }

    @Test
    fun `the slot limit defaults to 2 and accepts 1 up to the available processors`() {
        assertEquals(2, RealTimeConversionBusinessService.DEFAULT_SLOTS)
        assertEquals(1, RealTimeConversionBusinessService.checkSlots(1, 8))
        assertEquals(8, RealTimeConversionBusinessService.checkSlots(8, 8))
        for ((slots, processors) in listOf(0 to 8, 9 to 8, -1 to 8, 2 to 1)) {
            val failure = assertThrows<RealTimeConversionRuleViolation> { RealTimeConversionBusinessService.checkSlots(slots, processors) }
            assertEquals(RealTimeConversionRuleViolation.INVALID_SLOTS, failure.code)
        }
        assertEquals(1, RealTimeConversionBusinessService.checkSlots(1, 0), "at least one slot whatever the processors")
        assertEquals(1, RealTimeConversionBusinessService.slotsInForce(2, 1))
        assertEquals(2, RealTimeConversionBusinessService.slotsInForce(2, 4))
    }
}
