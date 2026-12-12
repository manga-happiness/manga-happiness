package app.mangahappiness.application.services

import app.mangahappiness.application.models.ChapterUpdatePosition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Base64

class ChapterUpdateCursorTest {
    private val cursor = ChapterUpdateCursor()

    @Test
    fun `preserves distinct positions with the same timestamp`() {
        val newer = ChapterUpdatePosition(1_800_000_000_000L, 102)
        val older = ChapterUpdatePosition(newer.discoveredAt, 101)
        val newerToken = cursor.encode("reader", newer)
        val olderToken = cursor.encode("reader", older)
        assertNotEquals(newerToken, olderToken)
        assertEquals(newer, cursor.decode("reader", newerToken))
        assertEquals(older, cursor.decode("reader", olderToken))
    }

    @Test
    fun `rejects tampered tokens and tokens of another account`() {
        val token = cursor.encode("reader", ChapterUpdatePosition(1_800_000_000_000L, 102))
        val bytes = Base64.getUrlDecoder().decode(token)
        bytes[12] = 101
        val tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        assertNull(cursor.decode("reader", tampered))
        assertNull(cursor.decode("other", token))
        assertNull(cursor.decode("reader", "malformed"))
    }
}
