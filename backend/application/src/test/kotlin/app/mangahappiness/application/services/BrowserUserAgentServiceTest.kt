package app.mangahappiness.application.services

import app.mangahappiness.application.models.BrowserUserAgent
import app.mangahappiness.application.models.BrowserUserAgentOrigin
import app.mangahappiness.application.stores.BrowserUserAgentStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class BrowserUserAgentServiceTest {
    private class MemoryStore : BrowserUserAgentStore {
        var value: BrowserUserAgent? = null
        var saves = 0

        override fun browserUserAgent(): BrowserUserAgent? = value

        override fun saveBrowserUserAgent(value: BrowserUserAgent) {
            saves++
            this.value = value
        }
    }

    @Test
    fun `stands in with the image's Chromium until a solver answers, then keeps what it answered`() {
        val store = MemoryStore()
        val answers = ArrayDeque(listOf(BrowserUserAgent("FlareSolverr/1", BrowserUserAgentOrigin.FLARESOLVERR, 0)))
        val changes = mutableListOf<String>()
        val service =
            BrowserUserAgentService(
                store,
                probe = { answers.removeFirstOrNull() ?: throw IllegalStateException("FlareSolverr is down") },
                fallback = { "Image/159" },
                now = { 42 },
            )
        service.onChange { changes += it }

        assertEquals(BrowserUserAgent("Image/159", BrowserUserAgentOrigin.IMAGE, 0), service.current())
        assertTrue(service.refresh())
        assertEquals(BrowserUserAgent("FlareSolverr/1", BrowserUserAgentOrigin.FLARESOLVERR, 42), service.current())
        assertEquals(listOf("FlareSolverr/1"), changes)

        // A failed refresh keeps the User-Agent sessions already share.
        assertFalse(service.refresh())
        assertEquals("FlareSolverr/1", service.userAgent())
        assertEquals(listOf("FlareSolverr/1"), changes)
    }

    @Test
    fun `announces only a different User-Agent, such as an updated FlareSolverr's`() {
        val store = MemoryStore()
        val changes = mutableListOf<String>()
        val service = BrowserUserAgentService(store, probe = { error("unused") }, fallback = { "Same/1" })
        service.onChange { changes += it }

        // The image's Chromium already gave the runner this one: saved, but nothing to send again.
        service.observe(BrowserUserAgent("Same/1", BrowserUserAgentOrigin.BROWSER, 0))
        assertEquals(emptyList<String>(), changes)
        service.observe(BrowserUserAgent("Same/1", BrowserUserAgentOrigin.BROWSER, 0))
        assertEquals(1, store.saves)
        service.observe(BrowserUserAgent("FlareSolverr/2", BrowserUserAgentOrigin.FLARESOLVERR, 0))
        assertEquals(listOf("FlareSolverr/2"), changes)
        assertThrows<IllegalArgumentException> { service.observe(BrowserUserAgent("Image/1", BrowserUserAgentOrigin.IMAGE, 0)) }
    }

    @Test
    fun `is unknown without a stored value or an image Chromium`() {
        val service = BrowserUserAgentService(MemoryStore(), probe = { error("unused") })

        assertNull(service.current())
        assertNull(service.userAgent())
    }
}
