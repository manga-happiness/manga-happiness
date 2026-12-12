package app.mangahappiness.domain

import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceItem
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceOutcome
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ChapterMaintenanceRunTest {
    private fun run(
        state: ChapterMaintenanceState = ChapterMaintenanceState.RUNNING,
        converted: Int = 40,
        failed: Int = 0,
        finishedAt: Long? = null,
        task: ChapterMaintenanceTask = ChapterMaintenanceTask.ImageFormat(ImageEncoding.Webp(55)),
    ) = ChapterMaintenanceRun("run", task, emptyList(), state, 100, converted, 0, failed, 1, 1, finishedAt)

    @Test
    fun `the counts always add up to the total and only a finished run has an end`() {
        assertEquals(60, run().remaining)
        assertThrows<IllegalArgumentException> { run(converted = 90, failed = 11) }
        assertThrows<IllegalArgumentException> { run(finishedAt = 5) }
        assertThrows<IllegalArgumentException> { run(state = ChapterMaintenanceState.CANCELLED) }
        assertThrows<IllegalArgumentException> { run().copy(revision = 0) }
        assertEquals(60, run(state = ChapterMaintenanceState.CANCELLED, finishedAt = 5).remaining)
        assertTrue(ChapterMaintenanceState.CANCELLING.active)
        assertTrue(ChapterMaintenanceState.RUNNING.active)
        assertFalse(ChapterMaintenanceState.COMPLETED.active)
        assertFalse(ChapterMaintenanceState.FAILED.active)
        assertThrows<IllegalArgumentException> { ChapterMaintenanceItem("d", 0, ChapterMaintenanceOutcome.FAILED) }
        assertThrows<IllegalArgumentException> { ChapterMaintenanceItem("d", 0, ChapterMaintenanceOutcome.CONVERTED, "CODE") }
        assertThrows<IllegalArgumentException> { ChapterMaintenanceItem("d", -1, ChapterMaintenanceOutcome.PENDING) }
    }

    @Test
    fun `the kind is derived from the task, with the parameters of that kind`() {
        val images = run()
        assertEquals(ChapterMaintenanceKind.IMAGE_FORMAT, images.kind)
        val task = images.task as ChapterMaintenanceTask.ImageFormat
        assertEquals(ImageEncoding.Webp(55), task.encoding)
        assertEquals(ImageFormat.WEBP, task.format)
        assertEquals(55, task.quality)
        assertEquals(ImageFormat.JPEG, ChapterMaintenanceTask.ImageFormat(ImageEncoding.Jpeg(10)).format)

        val container = run(task = ChapterMaintenanceTask.Container(OutputFormat.CBZ))
        assertEquals(ChapterMaintenanceKind.CONTAINER, container.kind)
        assertEquals(OutputFormat.CBZ, (container.task as ChapterMaintenanceTask.Container).target)
        assertEquals(ChapterMaintenanceKind.CONTAINER, ChapterMaintenanceTask.Container(OutputFormat.FOLDER).kind)

        // An image conversion always writes something: keeping every image is not a task.
        assertThrows<IllegalArgumentException> { ChapterMaintenanceTask.ImageFormat(ImageEncoding.Keep) }
    }

    @Test
    fun `an image conversion converts from every format by default, or only from its filter, never an empty one`() {
        val all = ChapterMaintenanceTask.ImageFormat(ImageEncoding.Jpeg(90))
        assertEquals(ImageConversionTarget.ALL_SOURCE_FORMATS, all.sources)
        assertEquals(ImageConversionTarget.allSources(ImageEncoding.Jpeg(90)), all.target)
        val onlyWebp = ChapterMaintenanceTask.ImageFormat(ImageEncoding.Png, setOf(ImageFormat.WEBP))
        assertEquals(ImageConversionTarget(ImageEncoding.Png, setOf(ImageFormat.WEBP)), onlyWebp.target)
        val empty = assertThrows<ImageEncodingRuleViolation> { ChapterMaintenanceTask.ImageFormat(ImageEncoding.Webp(80), emptySet()) }
        assertEquals(ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS, empty.code)
    }

    @Test
    fun `an image conversion writes JPEG or WebP with a quality from 1 to 100, or PNG without one`() {
        assertEquals(ImageEncoding.Jpeg(1), ImageEncoding.of(ImageFormat.JPEG, 1))
        assertEquals(ImageEncoding.Webp(100), ImageEncoding.of(ImageFormat.WEBP, 100))
        val png = ChapterMaintenanceTask.ImageFormat(ImageEncoding.Png)
        assertEquals(ImageFormat.PNG, png.format)
        assertNull(png.quality)
        for (format in listOf(ImageFormat.GIF, ImageFormat.AVIF)) {
            assertEquals(
                ImageEncodingRuleViolation.INVALID_FORMAT,
                assertThrows<ImageEncodingRuleViolation> { ImageEncoding.of(format, 80) }.code,
            )
        }
        assertEquals(
            ImageEncodingRuleViolation.INVALID_QUALITY,
            assertThrows<ImageEncodingRuleViolation> {
                ImageEncoding.of(ImageFormat.JPEG, 0)
            }.code,
        )
        assertEquals(
            ImageEncodingRuleViolation.INVALID_QUALITY,
            assertThrows<ImageEncodingRuleViolation> { ImageEncoding.of(ImageFormat.WEBP, 101) }.code,
        )
    }
}
