package app.mangahappiness.domain

import app.mangahappiness.domain.services.ChapterCommentsBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChapterCommentsTest {
    @Test
    fun `absolute HTTP(S) URLs with a host are kept as given`() {
        for (url in listOf("https://mangaplus.shueisha.co.jp/comments/5011", "http://example.test/c?id=1#top")) {
            assertEquals(url, ChapterCommentsBusinessService.publicUrl(url))
        }
    }

    @Test
    fun `relative, malformed, credentialed and non HTTP addresses are dropped`() {
        val rejected =
            listOf(
                null,
                "",
                "/comments/5011",
                "//example.test/comments",
                "https://",
                "https://user:secret@example.test/comments",
                "https://user@example.test/comments",
                "javascript:alert(1)",
                "ftp://example.test/comments",
                "HTTPS://example.test/comments",
                "https://example.test/a b",
                "https://example.test/a\nb",
                "https://example.test/" + "a".repeat(8192),
            )
        for (value in rejected) assertNull(ChapterCommentsBusinessService.publicUrl(value), value)
    }
}
