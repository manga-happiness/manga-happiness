package app.mangahappiness.application

import app.mangahappiness.application.models.ImageProbe
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.domain.models.image.ImageFormat
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ImageEngineModelsTest {
    @Test
    fun `an image with more than one page is animated`() {
        assertFalse(ImageProbe(ImageFormat.GIF, 10, 60, 1).animated)
        assertTrue(ImageProbe(ImageFormat.GIF, 10, 60, 2).animated)
        assertTrue(ImageProbe(ImageFormat.WEBP, 10, 60, 3).animated)
    }

    @Test
    fun `a region starts inside the image and is never empty`() {
        ImageRegion(0, 0, 1, 1)
        listOf(
            { ImageRegion(-1, 0, 1, 1) },
            { ImageRegion(0, -1, 1, 1) },
            { ImageRegion(0, 0, 0, 1) },
            { ImageRegion(0, 0, 1, 0) },
        ).forEach { region -> assertThrows<IllegalArgumentException> { region() } }
    }
}
