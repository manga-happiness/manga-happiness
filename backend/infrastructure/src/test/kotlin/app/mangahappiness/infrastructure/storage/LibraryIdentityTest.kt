package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.library.LibraryAdmission
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class LibraryIdentityTest {
    @TempDir lateinit var directory: Path
    private val upstream = "18446744073709551615"

    private fun snapshot(
        source: String,
        id: String = upstream,
    ) = CatalogSnapshot(MangaDetails(Manga(SourceReference(source, id, """{"id":"$id"}"""), "Title $source"), emptyList(), "fixture-a"), 20)

    @Test
    fun `migration keeps active download provenance and detachment never restores a binding on reinstall`() {
        val database = PersistenceFixture(directory.resolve("active.sqlite"))
        database.installFixtureSource("a")
        database.installFixtureSource("b")
        val library = libraryRepository(PersistenceFixture(directory.resolve("active.sqlite")))
        val entry = library.add(snapshot("a"))
        val queue = BusinessRepositories(database)
        val admitted =
            queue.submit(
                DownloadJob(
                    "active",
                    "a",
                    upstream,
                    "chapter",
                    "Original title",
                    "Original chapter",
                    SourceReference("a", "chapter", """{"opaque":"original-reference"}"""),
                    OutputOptions(false, true, 100),
                    createdAt = 1,
                    updatedAt = 1,
                    sourceRevision = "fixture-a",
                ),
            )
        assertTrue(queue.updateJob(admitted.copy(status = JobStatus.DOWNLOADING)))
        val before = queue.job(admitted.id)!!
        val migrated = library.migrate(entry.libraryId, entry.bindingRevision, snapshot("b", "destination"), "fixture-a")
        assertEquals(before, queue.job(admitted.id))
        assertEquals(
            "STALE_LIBRARY_BINDING",
            assertThrows(app.mangahappiness.application.QueueFailure::class.java) {
                queue.submit(
                    admitted.copy(id = "stale-admission", chapterId = "new", chapterReference = SourceReference("a", "new", "{}")),
                    LibraryAdmission(entry.libraryId, entry.bindingRevision),
                )
            }.code,
        )
        val destination =
            admitted.copy(
                id = "destination-admission",
                sourceId = "b",
                mangaId = "destination",
                chapterId = "new",
                chapterReference = SourceReference("b", "new", "{}"),
            )
        assertEquals(
            "b",
            queue.submit(destination, LibraryAdmission(migrated.libraryId, migrated.bindingRevision)).sourceId,
        )
        assertEquals(migrated.libraryId, before.libraryId)
        assertEquals("a", before.sourceId)
        assertEquals("b", library.entryById(before.libraryId!!)!!.canonicalSourceId)
        val storage = SourceRepositories(database)
        val removal =
            SourceLifecycleOperation(
                "remove-b",
                "b",
                SourceOperationKind.UNINSTALL,
                SourceOperationPhase.REMOVING,
                "fixture-a",
                null,
                null,
                null,
                null,
                2,
                2,
            )
        assertTrue(storage.beginOperation(removal))
        assertEquals(migrated.binding, library.entryById(entry.libraryId)!!.binding)
        val oldInstallation = storage.installation("b")!!
        for (intent in storage.cleanupJobs(removal.id)) storage.saveCleanup(intent.copy(complete = true))
        assertTrue(storage.completeRemoval(removal.copy(phase = SourceOperationPhase.SUCCEEDED, revision = 2)))
        val detached = library.entryById(entry.libraryId)!!
        assertNull(detached.binding)
        assertFalse(library.updateSnapshot(migrated.identity, migrated.membershipRevision, snapshot("b", "destination")))
        assertTrue(storage.createInstallation(oldInstallation.copy(revision = "reinstalled-b")))
        assertNull(library.entryById(entry.libraryId)!!.binding)
        assertEquals(before, queue.job(admitted.id))
        library.removeById(entry.libraryId)
        assertNull(queue.job(admitted.id)!!.libraryId)
    }

    @Test
    fun `entries retain stable IDs aliases and job associations across restart`() {
        val path = directory.resolve("upgrade.sqlite")
        val database = PersistenceFixture(path)
        database.installFixtureSource("a")
        database.installFixtureSource("b")
        val queue = BusinessRepositories(database)
        val job =
            queue.submit(
                DownloadJob(
                    "job",
                    "a",
                    upstream,
                    "chapter",
                    "Title",
                    "Chapter",
                    SourceReference("a", "chapter", "{}"),
                    OutputOptions(false, false, 100),
                    createdAt = 1,
                    updatedAt = 1,
                    sourceRevision = "fixture-a",
                ),
            )
        val original = libraryRepository(database)
        original.add(snapshot("a"))
        original.add(snapshot("b"))
        val upgraded = PersistenceFixture(path)
        val library = libraryRepository(upgraded)
        val a = library.entry(MangaIdentity("a", upstream))!!
        val b = library.entry(MangaIdentity("b", upstream))!!
        assertNotEquals(a.libraryId, b.libraryId)
        assertEquals(snapshot("a"), a.snapshot)
        assertEquals(a, library.resolve("a", upstream))
        assertEquals(a, library.resolve("wrong-source", a.libraryId))
        assertEquals(a.libraryId, BusinessRepositories(upgraded).job(job.id)!!.libraryId)
        assertEquals(a, libraryRepository(PersistenceFixture(path)).entryById(a.libraryId))
        val sources = SourceRepositories(upgraded)
        val removal =
            SourceLifecycleOperation(
                "remove-a",
                "a",
                SourceOperationKind.UNINSTALL,
                SourceOperationPhase.REMOVING,
                "fixture-a",
                null,
                null,
                null,
                null,
                30,
                30,
            )
        assertTrue(sources.beginOperation(removal))
        for (intent in sources.cleanupJobs(removal.id)) sources.saveCleanup(intent.copy(complete = true))
        assertTrue(sources.completeRemoval(removal.copy(phase = SourceOperationPhase.SUCCEEDED, revision = 2)))
        val detached = library.entryById(a.libraryId)!!
        assertNull(detached.binding)
        assertEquals("unknown", detached.canonicalSourceId)
        assertEquals(a.snapshot, detached.snapshot)
        assertEquals(a.addedAt, detached.addedAt)
        assertFalse(library.updateSnapshot(a.identity, a.membershipRevision, snapshot("a")))
        assertEquals(
            "LIBRARY_BINDING_CONFLICT",
            assertThrows(SourceFailure::class.java) {
                library.migrate(detached.libraryId, detached.bindingRevision, snapshot("b"), "fixture-a")
            }.code,
        )
        val migrated = library.migrate(detached.libraryId, detached.bindingRevision, snapshot("b", "other-upstream"), "fixture-a")
        assertEquals(a.libraryId, migrated.libraryId)
        assertEquals(a.addedAt, migrated.addedAt)
        assertEquals("b", migrated.canonicalSourceId)
        assertEquals(migrated, library.resolve("a", upstream))
        assertEquals(
            "STALE_LIBRARY_BINDING",
            assertThrows(SourceFailure::class.java) {
                library.migrate(detached.libraryId, detached.bindingRevision, snapshot("b", "third"), "fixture-a")
            }.code,
        )
        val historical = BusinessRepositories(upgraded).job(job.id)!!
        assertEquals(job.sourceId, historical.sourceId)
        assertEquals(job.sourceRevision, historical.sourceRevision)
        assertEquals(job.chapterReference, historical.chapterReference)
        assertEquals(a.libraryId, historical.libraryId)
        library.removeById(a.libraryId)
        assertNull(library.resolve("a", upstream))
        assertNull(BusinessRepositories(upgraded).job(job.id)!!.libraryId)
        assertEquals(b, library.entryById(b.libraryId))
    }
}
