package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.source.SourceReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class SqliteLibraryRepositoryTest {
    @TempDir lateinit var directory: Path

    private fun snapshot(
        source: String = "source",
        title: String = "Title",
    ): CatalogSnapshot {
        val id = "18446744073709551615"
        val manga = Manga(SourceReference(source, id, """{"id":"$id","metadata":{"opaque":[true,1]}}"""), title)
        val chapter = Chapter(SourceReference(source, "chapter", """{"id":"chapter"}"""), id, "Chapter")
        return CatalogSnapshot(MangaDetails(manga, listOf(chapter)), 100)
    }

    @Test
    fun `membership survives reopen is idempotent and rejects updates before removal or reinsertion`() {
        val path = directory.resolve("library.sqlite")
        val repository = libraryRepository(PersistenceFixture(path), { 200 })
        val original = repository.add(snapshot())
        assertEquals(original, repository.add(snapshot(title = "Ignored")))
        assertEquals(200, original.addedAt)
        val other = repository.add(snapshot("other"))
        assertNotEquals(original.identity, other.identity)
        val reopened = libraryRepository(PersistenceFixture(path))
        assertEquals(setOf(original, other), reopened.library().toSet())
        assertTrue(reopened.updateSnapshot(original.identity, original.membershipRevision, snapshot(title = "Updated")))
        assertEquals(
            "Updated",
            reopened
                .entry(original.identity)
                ?.snapshot
                ?.details
                ?.manga
                ?.title,
        )
        reopened.remove(original.identity)
        reopened.remove(original.identity)
        assertNull(reopened.entry(original.identity))
        assertFalse(reopened.updateSnapshot(original.identity, original.membershipRevision, snapshot()))
        val reinserted = reopened.add(snapshot(title = "New"))
        assertNotEquals(original.membershipRevision, reinserted.membershipRevision)
        assertFalse(reopened.updateSnapshot(original.identity, original.membershipRevision, snapshot(title = "Late")))
        assertEquals(reinserted, reopened.entry(original.identity))
        assertEquals(other, reopened.entry(MangaIdentity("other", original.identity.mangaId)))
    }

    @Test
    fun `chapter keys survive reopen, follow a repost and are given to chapters stored without one`() {
        val path = directory.resolve("keys.sqlite")
        val fixture = PersistenceFixture(path)
        val repository = libraryRepository(fixture, { 200 })
        val manga = snapshot().details.manga

        fun numbered(id: String) = Chapter(SourceReference("source", id, """{"id":"$id"}"""), manga.reference.id, "Capítulo 1", "1")
        val added = repository.add(CatalogSnapshot(MangaDetails(manga, listOf(numbered("obra/c1"))), 100))
        val key = checkNotNull(added.chapters.single().key)
        assertEquals(
            key,
            libraryRepository(PersistenceFixture(path))
                .entryById(added.libraryId)
                ?.chapters
                ?.single()
                ?.key,
        )

        repository.refreshSnapshot(
            added.identity,
            added.membershipRevision,
            CatalogSnapshot(MangaDetails(manga, listOf(numbered("c1"))), 300),
        )
        val reposted = checkNotNull(repository.entryById(added.libraryId)).chapters
        assertEquals(listOf("c1", "obra/c1"), reposted.map { it.id })
        assertEquals(listOf(key, key), reposted.map { it.key })
        assertEquals("c1", reposted.last().supersededBy)
    }

    @Test
    fun `invalid chapter snapshot rolls back entire insertion`() {
        val repository = libraryRepository(PersistenceFixture(directory.resolve("library.sqlite")))
        val value = snapshot()
        val invalid =
            value.copy(
                details =
                    value.details.copy(
                        chapters =
                            listOf(
                                value.details.chapters
                                    .single()
                                    .copy(mangaId = "wrong"),
                            ),
                    ),
            )
        assertThrows(IllegalArgumentException::class.java) { repository.add(invalid) }
        assertTrue(repository.library().isEmpty())
    }

    @Test
    fun `cache settings persist independently and invalid values preserve previous settings`() {
        val path = directory.resolve("library.sqlite")
        val repository = libraryRepository(PersistenceFixture(path))
        val business = BusinessRepositories(PersistenceFixture(path))
        val output = business.settings()
        assertEquals(CatalogCacheSettings(), repository.catalogCacheSettings())
        repository.saveCatalogCacheSettings(CatalogCacheSettings(10, 45))
        assertEquals(CatalogCacheSettings(10, 45), libraryRepository(PersistenceFixture(path)).catalogCacheSettings())
        assertThrows(IllegalArgumentException::class.java) { repository.saveCatalogCacheSettings(CatalogCacheSettings(0, 12)) }
        assertEquals(CatalogCacheSettings(10, 45), repository.catalogCacheSettings())
        assertEquals(output, business.settings())
    }
}
