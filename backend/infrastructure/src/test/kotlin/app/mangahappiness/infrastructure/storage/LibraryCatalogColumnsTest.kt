package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The library's title and cover columns, which searches read instead of the works' snapshots. */
@WithPersistence
class LibraryCatalogColumnsTest {
    @TempDir lateinit var directory: Path

    private fun PersistenceFixture.columns(): Map<String, Pair<String, Boolean>> =
        persistence.db.read {
            ServerLibraryEntriesTable.selectAll().associate {
                it[ServerLibraryEntriesTable.libraryId] to
                    (it[ServerLibraryEntriesTable.title] to it[ServerLibraryEntriesTable.sourceCover])
            }
        }

    @Test
    fun `the migration fills the columns of existing works from their snapshots`() {
        val fixture =
            PersistenceFixture(directory.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/catalog-columns"))
        assertEquals(
            mapOf(
                "lib-covered" to ("Veletric" to true),
                "lib-blank" to ("Ágape" to false),
                "lib-detached" to ("Solo" to false),
            ),
            fixture.columns(),
        )
        val candidates = fixture.bean<LibraryRepository>().candidates().associate { it.libraryId to (it.title to it.hasSourceCover) }
        // An unbound work never has a source cover, whatever its snapshot says.
        assertEquals(
            mapOf("lib-covered" to ("Veletric" to true), "lib-blank" to ("Ágape" to false), "lib-detached" to ("Solo" to false)),
            candidates,
        )
    }

    @Test
    fun `every write of a snapshot writes its title and cover too`() {
        val fixture = PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource() }
        val library = fixture.bean<LibraryRepository>()

        fun snapshot(
            title: String,
            cover: String?,
            mangaId: String = "manga",
        ) = CatalogSnapshot(MangaDetails(Manga(SourceReference("source", mangaId, "{}"), title, cover), emptyList(), "fixture-a"), 1)
        val entry = library.add(snapshot("First", "https://example.test/a.png"))
        assertEquals("First" to true, fixture.columns().getValue(entry.libraryId))
        assertEquals(listOf("First"), library.candidates().map { it.title })
        // A refreshed snapshot replaces them.
        assertEquals(true, library.updateSnapshot(entry.identity, entry.membershipRevision, snapshot("Second", " ")))
        assertEquals("Second" to false, fixture.columns().getValue(entry.libraryId))
        // A migration that keeps the title writes the kept one, as its snapshot shows it.
        val current = checkNotNull(library.entryById(entry.libraryId))
        val migrated =
            library.migrate(
                entry.libraryId,
                current.bindingRevision,
                snapshot("Third", "https://example.test/c.png", "other"),
                "fixture-a",
                "Kept",
            )
        assertEquals("Kept", migrated.snapshot.details.manga.title)
        assertEquals("Kept" to true, fixture.columns().getValue(entry.libraryId))
    }
}
