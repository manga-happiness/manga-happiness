package app.mangahappiness.application

import app.mangahappiness.application.models.ServedImageEncoding
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.services.ImageEncodingBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The encoding token and the announced type of an image served by the real-time conversion. */
class ServedImageEncodingTest {
    @Test
    fun `the token is empty for an image kept and names the encoding otherwise`() {
        assertEquals("", ServedImageEncoding.token(ImageEncoding.Keep))
        assertEquals("jpeg90", ServedImageEncoding.token(ImageEncoding.Jpeg(90)))
        assertEquals("webp80", ServedImageEncoding.token(ImageEncoding.Webp(80)))
        assertEquals("png", ServedImageEncoding.token(ImageEncoding.Png))
    }

    @Test
    fun `a kept image announces its stored type and no token`() {
        val kept = ServedImageEncoding.of(ImageEncoding.Keep, "image/webp")
        assertEquals(ServedImageEncoding("image/webp", ""), kept)
        assertFalse(kept.converted)
    }

    @Test
    fun `the announced type is the token's format`() {
        for (encoding in listOf(ImageEncoding.Jpeg(1), ImageEncoding.Jpeg(100), ImageEncoding.Webp(75), ImageEncoding.Png)) {
            val served = ServedImageEncoding.of(encoding, "image/avif")
            assertTrue(served.converted)
            assertEquals(encoding.format, ServedImageEncoding.format(served.contentType), "$encoding")
            assertTrue(served.token.startsWith(encoding.format!!.name.lowercase()), "$encoding")
        }
    }

    @Test
    fun `a page too tall for a WebP target is announced as JPEG at the target's quality`() {
        val target = ImageConversionTarget.allSources(ImageEncoding.Webp(80))
        val encoding = ImageEncodingBusinessService.writeAs(ImageFormat.PNG, false, 800, 20_000, target)
        assertEquals(ServedImageEncoding("image/jpeg", "jpeg80"), ServedImageEncoding.of(encoding, "image/png"))
        // A WebP that fits stays WebP.
        val fits = ImageEncodingBusinessService.writeAs(ImageFormat.PNG, false, 800, 16_000, target)
        assertEquals(ServedImageEncoding("image/webp", "webp80"), ServedImageEncoding.of(fits, "image/png"))
    }

    @Test
    fun `stored types map to their formats and back`() {
        for (format in ImageFormat.entries) {
            assertEquals(format, ServedImageEncoding.format(ServedImageEncoding.contentType(format)))
        }
        assertEquals(ImageFormat.JPEG, ServedImageEncoding.format("Image/JPEG; charset=binary"))
        assertNull(ServedImageEncoding.format("image/bmp"))
    }
}
