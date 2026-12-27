package app.mangahappiness.server.http

import io.ktor.server.plugins.BadRequestException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** The path segments authorization compares are the ones Ktor routing compares. */
class ApplicationPathsTest {
    @Test
    fun `repeated slashes are dropped as routing drops them`() {
        assertEquals(listOf("api", "users"), routingSegments("/api/users"))
        assertEquals(listOf("api", "users"), routingSegments("//api/users"))
        assertEquals(listOf("api", "users"), routingSegments("/api//users"))
        assertEquals(listOf("exemplo", "api", "users"), routingSegments("/exemplo//api/users"))
        assertEquals(emptyList<String>(), routingSegments("/"))
        assertEquals(emptyList<String>(), routingSegments(""))
    }

    @Test
    fun `a trailing slash keeps one empty segment`() {
        assertEquals(listOf("api", "users", ""), routingSegments("/api/users/"))
        assertEquals(listOf("api", "users", ""), routingSegments("/api/users//"))
        assertEquals(listOf(""), routingSegments("//"))
    }

    @Test
    fun `each segment is decoded on its own`() {
        assertEquals(listOf("api", "users"), routingSegments("/%61pi/%75sers"))
        assertEquals(listOf("api", "sources", "a/b", "preferences"), routingSegments("/api/sources/a%2Fb/preferences"))
        assertEquals(listOf("api", "a b"), routingSegments("/api/a%20b"))
    }

    @Test
    fun `invalid encoding is a bad request`() {
        assertThrows<BadRequestException> { routingSegments("/api/users%") }
        assertThrows<BadRequestException> { routingSegments("/api/%zz") }
    }

    @Test
    fun `the canonical path reads back as the same segments`() {
        for (segments in listOf(listOf("api", "users"), listOf("api", "sources", "a/b"), listOf("api", "a b", ""), listOf("api", "50%"))) {
            assertEquals(segments, routingSegments(pathOf(segments)))
        }
        assertEquals("/api/sources/a%2Fb", pathOf(listOf("api", "sources", "a/b")))
    }
}
