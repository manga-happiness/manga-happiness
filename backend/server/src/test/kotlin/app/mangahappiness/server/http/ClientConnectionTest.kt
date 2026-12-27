package app.mangahappiness.server.http

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `X-Forwarded-*` count only from the local connections a reverse proxy uses, by their last value. */
class ClientConnectionTest {
    @Test
    fun `local connections are trusted to forward`() {
        for (address in listOf("127.0.0.1", "::1", "10.1.2.3", "172.18.0.1", "192.168.1.10", "169.254.1.1", "fe80::1", "fd12::1")) {
            assertTrue(trustsForwarding(address), address)
        }
        for (address in listOf("203.0.113.7", "8.8.8.8", "100.64.0.1", "2001:db8::1", "localhost", "", "not-an-address")) {
            assertFalse(trustsForwarding(address), address)
        }
    }

    @Test
    fun `Caddy on the host or in Docker gives the client address`() {
        assertEquals("203.0.113.7", effectiveAddress("127.0.0.1", listOf("203.0.113.7")))
        assertEquals("203.0.113.7", effectiveAddress("172.18.0.1", listOf("203.0.113.7")))
        assertEquals("2001:db8::7", effectiveAddress("::1", listOf("2001:db8::7")))
    }

    @Test
    fun `nginx appending to a client value gives the address it saw`() {
        assertEquals("203.0.113.7", effectiveAddress("127.0.0.1", listOf("1.2.3.4, 203.0.113.7")))
        assertEquals("203.0.113.7", effectiveAddress("127.0.0.1", listOf("1.2.3.4", "203.0.113.7")))
    }

    @Test
    fun `a public connection cannot forge its address`() {
        assertEquals("198.51.100.9", effectiveAddress("198.51.100.9", listOf("10.0.0.1")))
        assertEquals("127.0.0.1", effectiveAddress("127.0.0.1", null))
        assertEquals("127.0.0.1", effectiveAddress("127.0.0.1", listOf("evil.example")))
        assertEquals("127.0.0.1", effectiveAddress("127.0.0.1", listOf("")))
    }

    @Test
    fun `the scheme is forwarded only by a local proxy`() {
        assertTrue(effectiveHttps("http", "127.0.0.1", listOf("https")))
        assertTrue(effectiveHttps("http", "172.18.0.1", listOf("http, https")))
        assertTrue(effectiveHttps("https", "203.0.113.7", null))
        assertFalse(effectiveHttps("http", "203.0.113.7", listOf("https")))
        assertFalse(effectiveHttps("http", "127.0.0.1", null))
        assertFalse(effectiveHttps("http", "127.0.0.1", listOf("https, http")))
    }
}
