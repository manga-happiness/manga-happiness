package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.stores.NsfwPreferenceStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.WorkNsfw
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.WorkNsfwBusinessService
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryPersistenceAdapter
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The NSFW classification of works: migration, propagation, editing, bulk disable and the list query. */
@WithPersistence
class WorkNsfwClassificationTest {
    @TempDir lateinit var directory: Path

    private fun snapshot(
        source: String,
        id: String,
    ) = CatalogSnapshot(MangaDetails(Manga(SourceReference(source, id, """{"id":"$id"}"""), "Title $id"), emptyList(), "fixture-a"), 20)

    private fun PersistenceFixture.install(
        id: String,
        nsfw: Boolean,
        revision: String = "fixture-a",
    ) {
        val base = fixtureInstallation(id, revision)
        SourceRepositories(this).createInstallation(base.copy(source = base.source.copy(nsfw = nsfw)))
    }

    @Test
    fun `an installation update writes its nsfw with its package`() {
        val path = directory.resolve("update.sqlite")
        val fixture = PersistenceFixture(path)
        fixture.install("source", nsfw = false)
        val storage = SourceRepositories(fixture)
        val current = storage.installation("source")!!
        assertTrue(storage.replaceInstallation(current.copy(revision = "next", source = current.source.copy(nsfw = true)), "fixture-a"))
        assertEquals(listOf(listOf("1")), SqliteBackupDatabase.rows(path, "source_installations", listOf("nsfw")))
        assertEquals(true, storage.installation("source")!!.source.nsfw)
    }

    @Test
    fun `admission copies the source value only while propagating and later changes never touch it`() {
        val path = directory.resolve("admission.sqlite")
        val fixture = PersistenceFixture(path)
        fixture.install("adult", nsfw = true)
        fixture.install("regular", nsfw = false)
        val library = libraryRepository(fixture)

        val copied = library.add(snapshot("adult", "a"))
        assertEquals(WorkNsfw.YES, copied.nsfw)
        assertEquals(WorkNsfw.NO, library.add(snapshot("regular", "r")).nsfw)

        library.savePropagateSourceNsfw(false)
        assertFalse(library.propagateSourceNsfw())
        val inherited = library.add(snapshot("adult", "b"))
        assertEquals(WorkNsfw.INHERIT, inherited.nsfw)
        assertTrue(WorkNsfwBusinessService.effective(inherited))
        assertEquals(WorkNsfw.YES, library.entryById(copied.libraryId)!!.nsfw, "changing the setting keeps admitted works")

        // A source update that drops `nsfw` changes inherited works only.
        val storage = SourceRepositories(fixture)
        val adult = storage.installation("adult")!!
        assertTrue(storage.replaceInstallation(adult.copy(revision = "next", source = adult.source.copy(nsfw = false)), "fixture-a"))
        assertTrue(WorkNsfwBusinessService.effective(library.entryById(copied.libraryId)!!))
        assertFalse(WorkNsfwBusinessService.effective(library.entryById(inherited.libraryId)!!))

        // Migrating to another source keeps the stored classification.
        val migrated = library.migrate(copied.libraryId, copied.bindingRevision, snapshot("regular", "moved"), "fixture-a")
        assertEquals(WorkNsfw.YES, migrated.nsfw)
    }

    @Test
    fun `editing refuses a concurrent change and bulk disable classifies every work as No`() {
        val fixture = PersistenceFixture(directory.resolve("edit.sqlite"))
        fixture.install("adult", nsfw = true)
        val library = libraryRepository(fixture)
        val work = library.add(snapshot("adult", "a"))
        val other = library.add(snapshot("adult", "b"))

        assertTrue(library.classify(work.libraryId, WorkNsfw.YES, WorkNsfw.INHERIT))
        assertFalse(library.classify(work.libraryId, WorkNsfw.YES, WorkNsfw.NO), "the editor saw an older classification")
        assertEquals(WorkNsfw.INHERIT, library.entryById(work.libraryId)!!.nsfw)

        assertEquals(2, library.disableAll())
        assertEquals(WorkNsfw.NO, library.entryById(work.libraryId)!!.nsfw)
        assertEquals(WorkNsfw.NO, library.entryById(other.libraryId)!!.nsfw)
        assertEquals(WorkNsfw.YES, library.add(snapshot("adult", "c")).nsfw, "a later admission propagates again")
    }

    @Test
    fun `the list query decides like the domain service for every combination`() {
        val fixture = PersistenceFixture(directory.resolve("truth.sqlite"))
        fixture.install("adult", nsfw = true)
        fixture.install("regular", nsfw = false)
        val library: LibraryPersistenceAdapter = libraryRepository(fixture)
        library.savePropagateSourceNsfw(false)
        val expected = mutableMapOf<String, Boolean>()
        for (source in listOf("adult", "regular", "missing")) {
            for (own in WorkNsfw.entries) {
                val entry = library.add(snapshot(source, "$source-$own"))
                assertTrue(library.classify(entry.libraryId, WorkNsfw.INHERIT, own) || own == WorkNsfw.INHERIT)
                val sourceNsfw = mapOf("adult" to true, "regular" to false)[source]
                expected[entry.libraryId] = WorkNsfwBusinessService.effective(own, sourceNsfw)
                assertEquals(expected[entry.libraryId], WorkNsfwBusinessService.effective(library.entryById(entry.libraryId)!!))
            }
        }
        assertEquals(expected, library.candidates().associate { it.libraryId to it.nsfw })
        assertNull(library.candidates().firstOrNull { it.libraryId !in expected })
    }

    @Test
    fun `each account keeps its own preference`() {
        val fixture =
            PersistenceFixture(directory.resolve("users.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))
        val store = fixture.bean<NsfwPreferenceStore>()
        val ana = "00000000-0000-4000-8000-000000000001"
        val bia = "00000000-0000-4000-8000-000000000002"
        assertTrue(store.hideNsfwOpds(ana))
        store.saveHideNsfwOpds(ana, false)
        assertFalse(store.hideNsfwOpds(ana))
        assertTrue(store.hideNsfwOpds(bia))
    }
}
