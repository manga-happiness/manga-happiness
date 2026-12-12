package app.mangahappiness.domain

import app.mangahappiness.domain.models.apikey.CbzMediaType
import app.mangahappiness.domain.models.apikey.OpdsAutomation
import app.mangahappiness.domain.models.apikey.OpdsKeyOptions
import app.mangahappiness.domain.models.apikey.ReadingApiKeyRuleViolation
import app.mangahappiness.domain.models.apikey.ReadingApiKeyScope
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.StreamImage
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.services.OpdsAutomationBusinessService
import app.mangahappiness.domain.services.OpdsStreamBusinessService
import app.mangahappiness.domain.services.ReadingProgressBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class OpdsRulesTest {
    @Test
    fun `keys get the documented OPDS defaults`() {
        val options = OpdsKeyOptions()
        assertTrue(options.recordProgress)
        assertFalse(options.markReadOnDownload)
        assertTrue(options.titleState)
        assertEquals(CbzMediaType.MODERN, options.cbzMediaType)
        assertEquals(emptySet<OpdsAutomation>(), options.automations)
        assertEquals(ReadingApiKeyScope.OPDS, ReadingApiKeyScope.fromWire("opds"))
    }

    @Test
    fun `each CBZ choice announces its media type`() {
        assertEquals("application/vnd.comicbook+zip", CbzMediaType.MODERN.mediaType)
        assertEquals("application/x-cbz", CbzMediaType.LEGACY.mediaType)
        assertEquals("application/x-cbr", CbzMediaType.COMPATIBLE.mediaType)
        assertEquals(CbzMediaType.LEGACY, CbzMediaType.fromWire("legacy"))
        assertEquals(
            ReadingApiKeyRuleViolation.INVALID_MEDIA_TYPE,
            assertThrows<ReadingApiKeyRuleViolation> { CbzMediaType.fromWire("zip") }.code,
        )
    }

    @Test
    fun `automations round trip and unknown items are refused`() {
        listOf("readahead", "removal", "tracker:3f2a-b").forEach { assertEquals(it, OpdsAutomation.fromWire(it).wire) }
        assertEquals(OpdsAutomation.Tracker("3f2a-b"), OpdsAutomation.fromWire("tracker:3f2a-b"))
        listOf("webhooks", "tracker:", "tracker:a/b", "").forEach {
            assertEquals(
                ReadingApiKeyRuleViolation.INVALID_AUTOMATION,
                assertThrows<ReadingApiKeyRuleViolation> { OpdsAutomation.fromWire(it) }.code,
            )
        }
    }

    @Test
    fun `readahead is offered only to curators and trackers follow the connections`() {
        assertEquals(
            listOf(OpdsAutomation.Removal, OpdsAutomation.Tracker("a")),
            OpdsAutomationBusinessService.offered(UserRole.READER, listOf("a")),
        )
        listOf(UserRole.CURATOR, UserRole.ADMIN).forEach {
            assertEquals(listOf(OpdsAutomation.Readahead, OpdsAutomation.Removal), OpdsAutomationBusinessService.offered(it, emptyList()))
        }
    }

    @Test
    fun `chosen items not allowed now are ignored and apply again when allowed`() {
        val chosen = setOf(OpdsAutomation.Readahead, OpdsAutomation.Removal, OpdsAutomation.Tracker("gone"), OpdsAutomation.Tracker("a"))
        assertEquals(
            setOf(OpdsAutomation.Removal, OpdsAutomation.Tracker("a")),
            OpdsAutomationBusinessService.effective(chosen, UserRole.READER, listOf("a")),
        )
        assertEquals(
            setOf(OpdsAutomation.Readahead, OpdsAutomation.Removal, OpdsAutomation.Tracker("a")),
            OpdsAutomationBusinessService.effective(chosen, UserRole.CURATOR, listOf("a")),
        )
        assertEquals(
            setOf("a"),
            OpdsAutomationBusinessService.trackerConnections(setOf(OpdsAutomation.Removal, OpdsAutomation.Tracker("a"))),
        )
    }

    @Test
    fun `stream images become positions of their source page and part`() {
        val images = listOf(StreamImage(0, 1), StreamImage(1, 1), StreamImage(1, 2), StreamImage(2, 1))
        assertEquals(ReadingPosition(0, 1, 0), OpdsStreamBusinessService.position(images, 0))
        assertEquals(ReadingPosition(1, 2, 2), OpdsStreamBusinessService.position(images, 2))
        assertTrue(OpdsStreamBusinessService.isLast(images, 3))
        assertFalse(OpdsStreamBusinessService.isLast(images, 2))
    }

    @Test
    fun `an image of the first source page does not start an unread chapter`() {
        val images = listOf(StreamImage(0, 1), StreamImage(0, 2), StreamImage(1, 1))
        val position = OpdsStreamBusinessService.position(images, 1)
        assertNull(ReadingProgressBusinessService.applied(null, ProgressChange.Position(position)))
    }

    @Test
    fun `a saved position maps back to the stream by page and part, then by index`() {
        val images = listOf(StreamImage(0, 1), StreamImage(1, 1), StreamImage(1, 2), StreamImage(2, 1))
        assertEquals(2, OpdsStreamBusinessService.index(images, ReadingPosition(1, 2, 9)))
        // Saved online, without the split: the first part of the same page.
        assertEquals(1, OpdsStreamBusinessService.index(images, ReadingPosition(1, 1, 1)))
        assertEquals(1, OpdsStreamBusinessService.index(images, ReadingPosition(1, 3, 7)))
        assertEquals(3, OpdsStreamBusinessService.index(images, ReadingPosition(40, 1, 3)))
        assertNull(OpdsStreamBusinessService.index(images, ReadingPosition(40, 1, 40)))
    }
}
