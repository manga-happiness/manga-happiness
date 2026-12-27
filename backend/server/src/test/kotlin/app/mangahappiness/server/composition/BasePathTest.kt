package app.mangahappiness.server.composition

import app.mangahappiness.server.http.pathOf
import app.mangahappiness.server.http.routingSegments
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class BasePathTest {
    @Test
    fun `blank and slash are the root, which changes nothing`() {
        for (value in listOf("", " ", "/")) {
            val root = BasePath.parse(value)
            assertTrue(root.isRoot, value)
            assertEquals("", root.prefix)
            assertEquals("/", root.cookiePath)
            assertEquals(listOf("api", "health"), root.strip(routingSegments("/api/health")))
            assertFalse(root.isBare(routingSegments("/")))
        }
    }

    @Test
    fun `equivalent spellings normalize to one prefix`() {
        for (value in listOf("exemplo", "/exemplo", "/exemplo/")) {
            assertEquals("/exemplo", BasePath.parse(value).prefix, value)
        }
        assertEquals("/apps/manga", BasePath.parse("/apps/manga").prefix)
        assertEquals("/a.b_c~d-1", BasePath.parse("a.b_c~d-1/").prefix)
    }

    @Test
    fun `invalid values stop startup naming only the variable`() {
        for (value in listOf("/a/../b", "/a//b", "/a%2Fb", "/a b", "/./a", "/a?b", "/a#b", "/a\\b", "//", "/ação")) {
            val failure = assertThrows<IllegalStateException>(value) { BasePath.parse(value) }
            assertEquals("Configuration value MANGA_BASE_PATH is not a valid path prefix", failure.message, value)
        }
    }

    @Test
    fun `paths are stripped only below the prefix`() {
        val path = BasePath.parse("/exemplo")

        fun strip(raw: String) = path.strip(routingSegments(raw))?.let(::pathOf)
        assertEquals("/api/health", strip("/exemplo/api/health"))
        assertEquals("/api/health", strip("/exemplo//api/health"))
        assertEquals("/api/health", strip("//exemplo/api/health"))
        assertEquals("/api/health", strip("/%65xemplo/api/health"))
        assertEquals("/", strip("/exemplo/"))
        assertNull(strip("/exemplo"))
        assertNull(strip("/api/health"))
        assertNull(strip("/exemplo2/api/health"))
        assertTrue(path.isBare(routingSegments("/exemplo")))
        assertFalse(path.isBare(routingSegments("/exemplo/")))
        assertEquals("/exemplo/", path.cookiePath)
    }

    @Test
    fun `the public address agrees with the prefix`() {
        val path = BasePath.parse("/exemplo")
        assertEquals("https://host/exemplo", path.publicBase("https://host"))
        assertEquals("https://host/exemplo", path.publicBase("https://host/"))
        assertEquals("https://host/exemplo", path.publicBase("https://host/exemplo/"))
        assertEquals("https://host:8443/exemplo", path.publicBase("https://host:8443/exemplo"))
        for (other in listOf("https://host/outro", "https://host/exemplo/sub", "not a url")) {
            val failure = assertThrows<IllegalStateException>(other) { path.publicBase(other) }
            assertFalse(failure.message.orEmpty().contains("host"), failure.message)
        }
        val root = BasePath.parse("")
        assertEquals("http://localhost:8080", root.publicBase("http://localhost:8080"))
        assertEquals("https://host", root.publicBase("https://host/"))
        assertThrows<IllegalStateException> { root.publicBase("https://host/outro") }
    }
}
