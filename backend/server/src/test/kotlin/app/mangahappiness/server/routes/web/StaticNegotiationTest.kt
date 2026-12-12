package app.mangahappiness.server.routes.web

import app.mangahappiness.server.http.CacheControls
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StaticNegotiationTest {
    @Test
    fun `selects Brotli before gzip among acceptable available encodings`() {
        val both = setOf("br", "gzip")
        assertNull(staticEncoding(null, both))
        assertNull(staticEncoding("identity, deflate", both))
        assertNull(staticEncoding("br;q=0, gzip;q=0", both))
        assertNull(staticEncoding("br;q=2, gzip;q=typo", both))
        assertEquals("br", staticEncoding("gzip, BR; q=0.1", both))
        assertEquals("br", staticEncoding("*", both))
        assertEquals("gzip", staticEncoding("br;q=0, *;q=0.8", both))
        assertEquals("gzip", staticEncoding("br, gzip", setOf("gzip")))
        assertNull(staticEncoding("br, gzip", emptySet()))
    }

    @Test
    fun `compares a tag weakly against the request list`() {
        val tag = "\"abc-br\""
        assertTrue(staticTagMatches("*", tag))
        assertTrue(staticTagMatches("\"other\", W/$tag", tag))
        assertTrue(staticTagMatches("\"other,tag\", W/$tag", tag))
        assertTrue(staticTagMatches(tag, tag))
        assertFalse(staticTagMatches(null, tag))
        assertFalse(staticTagMatches("W/\"abc\"", tag))
        assertFalse(staticTagMatches("\"other,*,tag\"", tag))
    }

    @Test
    fun `uses the position in the Angular output for cache policy`() {
        for (path in listOf("/main-X.js", "/worker-Y.mjs", "/styles-Z.css", "/media/a.woff2")) {
            assertEquals(CacheControls.IMMUTABLE, staticCacheControl(path), path)
        }
        for (path in listOf("/index.html", "/third-party/novnc/core/rfb.js", "/media-other/a.woff2", "/logo.svg")) {
            assertEquals(CacheControls.NO_CACHE, staticCacheControl(path), path)
        }
    }
}
