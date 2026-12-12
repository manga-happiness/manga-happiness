package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.image.ImageGeometry
import app.mangahappiness.domain.models.image.ImageSlice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImageGeometryTest {
    @Test
    fun `literal integer threshold equal heights and last remainder preserve every row`() {
        val plan = ImageGeometry.plan(1000, 12000, 4096)
        assertTrue(plan.split)
        assertEquals(listOf(ImageSlice(0, 4000), ImageSlice(4000, 4000), ImageSlice(8000, 4000)), (0..2).map(plan::slice))
        assertFalse(ImageGeometry.plan(1000, 3999, 1000).split)
        assertEquals(4, ImageGeometry.plan(1000, 4000, 1000).parts)
        val remainder = ImageGeometry.plan(1000, 12001, 4096)
        assertEquals(ImageSlice(8000, 4001), remainder.slice(2))
        assertFalse(ImageGeometry.plan(1000, 12000, 20000).split)
        assertFalse(ImageGeometry.plan(1000, 12000, 4096, enabled = false).split)
        assertFalse(ImageGeometry.plan(1000, 12000, 4096, animated = true).split)
        val large = ImageGeometry.plan(1, Int.MAX_VALUE, Int.MAX_VALUE - 1)
        assertEquals(2, large.parts)
        assertEquals(Int.MAX_VALUE, large.slice(1).top + large.slice(1).height)
    }
}
