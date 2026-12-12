package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.SourceReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CatalogModelsTest {
    @Test
    fun `job snapshot permits unavailable optional manga data without changing output options`() {
        val chapter = SourceReference("source", "chapter", """{"id":"chapter"}""")
        val options = DownloadSettings(saveAsCbz = false, splitTallImages = false).outputOptions()
        val job = DownloadJob("job", "source", "manga", "chapter", "Title", "Chapter", chapter, options, createdAt = 1, updatedAt = 1)
        assertEquals(null, job.mangaSnapshot)
        val manga = Manga(SourceReference("source", "manga", """{"id":"manga"}"""), "Title")
        val withSnapshot = job.copy(mangaSnapshot = manga)
        assertEquals(null, withSnapshot.mangaSnapshot?.coverUrl)
        assertEquals(manga.reference, withSnapshot.mangaSnapshot?.reference)
        assertEquals(job.options, withSnapshot.options)
        assertEquals(job.chapterReference, withSnapshot.chapterReference)
    }

    @Test
    fun `identity preserves source and full upstream text`() {
        val id = "18446744073709551615"
        val first = MangaIdentity("first", id)
        val second = MangaIdentity("second", id)
        assertNotEquals(first, second)
        assertEquals(id, first.mangaId)
        val reference = SourceReference(first.sourceId, id, """{"id":"$id","metadata":{"nested":[1,true]}}""")
        val snapshot = CatalogSnapshot(MangaDetails(Manga(reference, "Title"), emptyList()), 123)
        assertEquals(
            reference,
            LibraryEntry(first, snapshot, 123, "revision")
                .snapshot.details.manga.reference,
        )
        assertThrows(IllegalArgumentException::class.java) { LibraryEntry(second, snapshot, 123, "revision") }
    }

    @Test
    fun `ttl defaults and duration conversion are safe`() {
        assertEquals(CatalogCacheSettings(30, 30), CatalogCacheSettings())
        assertThrows(IllegalArgumentException::class.java) { CatalogCacheSettings(0, 30) }
        assertThrows(IllegalArgumentException::class.java) { CatalogCacheSettings(30, -1) }
        assertThrows(IllegalArgumentException::class.java) { CatalogCacheSettings(Long.MAX_VALUE, 30) }
        val maximum = CatalogCacheSettings.MAX_TTL_MINUTES
        assertEquals(maximum * 60_000, Math.multiplyExact(CatalogCacheSettings(maximum, 1).searchTtlMinutes, 60_000))
    }
}
