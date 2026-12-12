package app.mangahappiness.application.services

import app.mangahappiness.application.models.ChapterConversionOrigin
import app.mangahappiness.application.models.ChapterConversionTally
import app.mangahappiness.application.models.ImageWriteReason
import app.mangahappiness.domain.models.image.ImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChapterConversionLogTest {
    @Test
    fun `the tally counts converted, JPEG and kept images with their bytes before and after`() {
        val tally = ChapterConversionTally()
        assertFalse(tally.changed)
        tally.kept(100)
        tally.written(ImageWriteReason.TARGET, 1_000, 400)
        tally.written(ImageWriteReason.TARGET, 2_000, 900)
        tally.written(ImageWriteReason.JPEG_BY_SIZE, 5_000, 3_000)
        tally.asJpeg(10, 20)
        tally.converted(1, 2)
        assertTrue(tally.changed)
        assertEquals(listOf(3, 2, 1), listOf(tally.converted, tally.asJpeg, tally.kept))
        assertEquals(100L + 1_000 + 2_000 + 5_000 + 10 + 1, tally.bytesBefore)
        assertEquals(100L + 400 + 900 + 3_000 + 20 + 2, tally.bytesAfter)
    }

    @Test
    fun `the parts of a split image count one image each against the bytes of the image received`() {
        val tally = ChapterConversionTally()
        tally.parts(9_000, 2, 1, 4_500)
        tally.parts(1_000, 0, 3, 600)
        assertTrue(tally.changed)
        assertEquals(listOf(2, 4, 0), listOf(tally.converted, tally.asJpeg, tally.kept))
        assertEquals(10_000L to 5_100L, tally.bytesBefore to tally.bytesAfter)
        assertThrows(IllegalArgumentException::class.java) { tally.parts(1, 0, 0, 1) }
    }

    @Test
    fun `one INFO line with the counts and sizes, by origin`() {
        val tally = ChapterConversionTally()
        repeat(39) { tally.converted(1_000, 500) }
        tally.asJpeg(48_000, 9_000)
        tally.kept(700)
        assertEquals(
            "Image conversion (maintenance): download d-1 (work \"Work\", chapter \"Chapter 1\") to WEBP: " +
                "39 images converted, 1 as JPEG, 1 kept, 87700 -> 29200 bytes",
            ChapterConversionLog.converted(ChapterConversionOrigin.MAINTENANCE, "d-1", "Work", "Chapter 1", ImageFormat.WEBP, tally),
        )
        assertEquals(
            "Image conversion (save): download job-7 (work \"Work\", chapter \"Chapter 1\") to WEBP: " +
                "39 images converted, 1 as JPEG, 1 kept, 87700 -> 29200 bytes",
            ChapterConversionLog.converted(ChapterConversionOrigin.SAVE, "job-7", "Work", "Chapter 1", ImageFormat.WEBP, tally),
        )
    }

    @Test
    fun `nothing changed - no line`() {
        val tally = ChapterConversionTally()
        repeat(3) { tally.kept(10) }
        assertNull(ChapterConversionLog.converted(ChapterConversionOrigin.SAVE, "job", "Work", "Chapter", ImageFormat.JPEG, tally))
        assertNull(
            ChapterConversionLog.converted(
                ChapterConversionOrigin.MAINTENANCE,
                "d",
                "Work",
                "Chapter",
                ImageFormat.JPEG,
                ChapterConversionTally(),
            ),
        )
    }

    @Test
    fun `one WARN line with the code and what happened to the chapter`() {
        assertEquals(
            "Image conversion (maintenance): download d-1 (work \"Work\", chapter \"Chapter\") to JPEG failed " +
                "and kept its original output, code IMAGE_ENGINE_FAILED",
            ChapterConversionLog.failed(
                ChapterConversionOrigin.MAINTENANCE,
                "d-1",
                "Work",
                "Chapter",
                ImageFormat.JPEG,
                "IMAGE_ENGINE_FAILED",
            ),
        )
        assertEquals(
            "Image conversion (save): download job-7 (work \"Work\", chapter \"Chapter\") to WEBP failed " +
                "and was saved unconverted, code IMAGE_ENGINE_TIMEOUT",
            ChapterConversionLog.failed(ChapterConversionOrigin.SAVE, "job-7", "Work", "Chapter", ImageFormat.WEBP, "IMAGE_ENGINE_TIMEOUT"),
        )
        // A chapter that no longer exists is named by its id only.
        assertEquals(
            "Image conversion (maintenance): download gone to WEBP failed and kept its original output, code CHAPTER_CHANGED",
            ChapterConversionLog.failed(ChapterConversionOrigin.MAINTENANCE, "gone", null, null, ImageFormat.WEBP, "CHAPTER_CHANGED"),
        )
    }
}
