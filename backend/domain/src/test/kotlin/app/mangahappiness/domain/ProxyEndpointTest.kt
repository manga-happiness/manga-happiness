package app.mangahappiness.domain

import app.mangahappiness.domain.models.proxies.EmptyProxyCoverage
import app.mangahappiness.domain.models.proxies.InvalidProxyAddress
import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ProxyEndpointTest {
    @Test
    fun `accepts HTTP proxies with DNS names IPv4 and IPv6`() {
        assertEquals(ProxyEndpoint("proxy.example", 3128), ProxyEndpoint.parse("http://Proxy.Example:3128"))
        assertEquals(ProxyEndpoint("127.0.0.1", 1), ProxyEndpoint.parse("http://127.0.0.1:1"))
        assertEquals(ProxyEndpoint("2001:db8::1", 65535), ProxyEndpoint.parse("http://[2001:db8::1]:65535"))
    }

    @Test
    fun `rejects schemes and URL components outside the proxy address`() {
        val addresses =
            listOf(
                "socks5://proxy:1080",
                "https://proxy:3128",
                "http://:3128",
                "http://proxy",
                "http://proxy:0",
                "http://proxy:65536",
                "http://proxy:3128/",
                "http://proxy:3128?q",
                "http://proxy:3128#fragment",
            )
        addresses.forEach { address ->
            assertThrows<InvalidProxyAddress> { ProxyEndpoint.parse(address) }
        }
        assertThrows<InvalidProxyAddress> { ProxyEndpoint("proxy/", 3128) }
    }

    @Test
    fun `address errors omit credentials even when URI parsing fails`() {
        listOf("http://user:secret@proxy:8080", "http://user:secret %zz@proxy:8080").forEach { address ->
            val error = assertThrows<InvalidProxyAddress> { ProxyEndpoint.parse(address) }
            assertEquals("INVALID_PROXY_ADDRESS", error.message)
            assertNull(error.cause)
        }
    }

    @Test
    fun `selected coverage needs at least one category`() {
        assertThrows<EmptyProxyCoverage> { ProxyCoverage.Selected(emptySet()) }
    }
}
