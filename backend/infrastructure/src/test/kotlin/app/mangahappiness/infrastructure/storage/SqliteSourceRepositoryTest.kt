package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.domain.models.source.repository.RepositoryStatus
import app.mangahappiness.domain.models.source.repository.SourceRepository
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SourceSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class SqliteSourceRepositoryTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `URL editing preserves history and fences stale catalog callbacks and duplicate origins`() {
        val path = directory.resolve("repository-edit.sqlite")
        val storage = SourceRepositories(PersistenceFixture(path))
        val initial = storage.registerRepository(SourceRepository("peer", "https://peer.test/index.json", 1))
        val query = storage.beginRefresh(initial.id, 2)!!
        storage.completeRefresh(initial.id, query.queryRevision, listOf(source()), 3, "Peer library")
        val confirmed = storage.repository(initial.id)!!
        assertEquals("Peer library", confirmed.name)
        storage.registerRepository(SourceRepository("other", "https://other.test/index.json", 1))
        assertEquals(
            "REPOSITORY_URL_CONFLICT",
            assertThrows(app.mangahappiness.application.SourceManagementFailure::class.java) {
                storage.updateRepositoryUrl(initial.id, "https://other.test/index.json", confirmed.revision)
            }.code,
        )
        val moved = storage.updateRepositoryUrl(initial.id, "https://peer.test/v2/index.json", confirmed.revision)
        assertEquals(listOf(initial.url), moved.previousUrls)
        assertNull(moved.name)
        assertTrue(storage.offers(initial.id).isEmpty())
        assertFalse(storage.completeRefresh(initial.id, query.queryRevision, listOf(source()), 4, "Old response"))
        assertEquals(
            "STALE_REPOSITORY",
            assertThrows(app.mangahappiness.application.SourceManagementFailure::class.java) {
                storage.updateRepositoryUrl(initial.id, initial.url, confirmed.revision)
            }.code,
        )
        val current = storage.beginRefresh(initial.id, 5)!!
        storage.completeRefresh(initial.id, current.queryRevision, listOf(source()), 6, "Moved peer library")
        val reopened = SourceRepositories(PersistenceFixture(path)).repository(initial.id)!!
        assertEquals("Moved peer library", reopened.name)
        assertEquals(moved.url, reopened.url)
        assertEquals(listOf(initial.url), reopened.previousUrls)
    }

    private fun source(version: String = "1.0.0") =
        AvailableSource(
            SourceDescriptor("18446744073709551615", "Controlled source", "pt-br", version, mapOf("popular" to false)),
            1,
            1,
            "a".repeat(64),
            8192,
            true,
            null,
            false,
            SourcePackageReference(
                """{"manifest":{"id":"18446744073709551615","version":"$version"},"package":{"opaqueId":"18446744073709551615"}}""",
            ),
        )

    private fun operation(
        id: String,
        repository: SourceRepository,
        target: AvailableSource,
    ) = SourceLifecycleOperation(
        id,
        target.descriptor.id,
        SourceOperationKind.UPDATE,
        SourceOperationPhase.PREPARING,
        "installed-a",
        "installed-b",
        target,
        repository.id,
        repository.url,
        200,
        200,
    )

    @Test
    fun `origins offers installation revisions and owned operation barriers survive reopen without source credentials`() {
        val path = directory.resolve("sources.sqlite")
        val database = PersistenceFixture(path)
        var next = 0
        val sources = SourceRepositories(database) { "offer-${next++}" }
        val a = sources.registerRepository(SourceRepository("a", "https://a.example/index.json?edition=1", 100))
        val b = sources.registerRepository(SourceRepository("b", "https://b.example/index.json", 101))
        assertEquals(a, sources.registerRepository(a.copy(id = "duplicate", createdAt = 999)))
        assertEquals(RepositoryStatus.NEVER_QUERIED, a.status)
        for (repository in listOf(a, b)) {
            val query = sources.beginRefresh(repository.id, 110)!!
            assertTrue(sources.completeRefresh(repository.id, query.queryRevision, listOf(source()), 120))
        }
        assertEquals(2, sources.offers().size)
        val installation =
            SourceInstallation(source().descriptor.id, "installed-a", SourceOriginKind.REPOSITORY, a.id, a.url, source(), 150)
        assertTrue(sources.createInstallation(installation))
        assertFalse(sources.createInstallation(installation.copy(repositoryId = b.id, originUrl = b.url)))
        val operation = operation("update", a, source("1.1.0"))
        assertTrue(sources.beginOperation(operation))
        assertFalse(sources.beginOperation(operation.copy(id = "concurrent")))
        val reopened = SourceRepositories(PersistenceFixture(path))
        assertEquals(installation, reopened.installation(installation.sourceId))
        assertEquals(operation, reopened.operation(operation.id))
        assertEquals(operation.id, reopened.barrier(operation.sourceId)!!.operationId)
        assertEquals(listOf(reopened.barrier(operation.sourceId)), reopened.barriers())
        // The offers of the installed sources only, from every repository, without the rest of the catalog.
        assertEquals(reopened.offers(), reopened.offersOf(listOf(installation.sourceId, installation.sourceId)))
        assertTrue(reopened.offersOf(listOf("not-offered")).isEmpty())
        assertTrue(reopened.offersOf(emptyList()).isEmpty())
        assertEquals(
            reopened.installations() to reopened.barriers(),
            reopened.read { reopened.installations() to reopened.barriers() },
        )
        assertEquals(
            source().reference,
            reopened
                .offers(a.id)
                .single()
                .source.reference,
        )
        assertEquals(
            "18446744073709551615",
            reopened
                .offers(b.id)
                .single()
                .source.descriptor.id,
        )
        assertEquals(RepositoryStatus.CURRENT, reopened.repository(a.id)!!.status)
        assertFalse(Regex("cookie_jar|browser_profile|user_agent", RegexOption.IGNORE_CASE).containsMatchIn(database.persistedBytes()))
    }

    @Test
    fun `stale refreshes and terminal callbacks cannot replace current data or release another operation barrier`() {
        val path = directory.resolve("fencing.sqlite")
        val sources = SourceRepositories(PersistenceFixture(path))
        val peer = SourceRepositories(PersistenceFixture(path))
        val repository = sources.registerRepository(SourceRepository("repo", "https://repo.example/index.json", 1))
        val old = sources.beginRefresh(repository.id, 2)!!
        val current = sources.beginRefresh(repository.id, 3)!!
        assertTrue(sources.completeRefresh(repository.id, current.queryRevision, listOf(source("2.0.0")), 4))
        assertFalse(sources.completeRefresh(repository.id, old.queryRevision, listOf(source("1.0.0")), 5))
        val failed = sources.beginRefresh(repository.id, 6)!!
        assertTrue(sources.failRefresh(repository.id, failed.queryRevision, "HTTP_ERROR", 7))
        assertEquals(RepositoryStatus.STALE, sources.repository(repository.id)!!.status)
        assertEquals(
            "2.0.0",
            sources
                .offers()
                .single()
                .source.descriptor.version,
        )
        val first = operation("first", repository, source("2.0.0"))
        sources.createInstallation(
            SourceInstallation(first.sourceId, "installed-a", SourceOriginKind.REPOSITORY, repository.id, repository.url, source(), 1),
        )
        assertTrue(sources.beginOperation(first))
        val waiting = first.copy(phase = SourceOperationPhase.WAITING_FOR_DOWNLOADS, revision = 2, updatedAt = 8)
        assertTrue(sources.saveOperation(waiting, 1))
        assertFalse(peer.saveOperation(first.copy(phase = SourceOperationPhase.FAILED, revision = 2), 1))
        val cancelled = waiting.copy(phase = SourceOperationPhase.CANCELLED, revision = 3)
        assertTrue(sources.saveOperation(cancelled, 2))
        assertNull(sources.barrier(first.sourceId))
        val second = first.copy(id = "second")
        assertTrue(sources.beginOperation(second))
        assertFalse(peer.saveOperation(cancelled.copy(phase = SourceOperationPhase.FAILED, revision = 4), 3))
        assertEquals(second.id, peer.barrier(second.sourceId)!!.operationId)
        val stale = peer.installation(second.sourceId)!!
        val updated = stale.copy(revision = "installed-b")
        assertTrue(sources.replaceInstallation(updated, stale.revision))
        assertFalse(peer.replaceInstallation(stale.copy(revision = "unexpected"), stale.revision))
        assertEquals(updated, peer.installation(second.sourceId))
    }

    @Test
    fun `repository removal keeps installed code provenance and operation targets while removing only its offers`() {
        val sources = SourceRepositories(PersistenceFixture(directory.resolve("removed-origin.sqlite")))
        val repository = sources.registerRepository(SourceRepository("repo", "https://repo.example/index.json", 1))
        val query = sources.beginRefresh(repository.id, 2)!!
        sources.completeRefresh(repository.id, query.queryRevision, listOf(source()), 3)
        val installed =
            SourceInstallation(
                source().descriptor.id,
                "installed-a",
                SourceOriginKind.REPOSITORY,
                repository.id,
                repository.url,
                source(),
                4,
            )
        sources.createInstallation(installed)
        val operation = operation("update", repository, source("1.1.0"))
        sources.beginOperation(operation)
        sources.removeRepository(repository.id)
        assertTrue(sources.offers().isEmpty())
        assertEquals(installed.copy(repositoryId = null), sources.installation(installed.sourceId))
        assertEquals(operation.copy(repositoryId = null), sources.operation(operation.id))
        assertFalse(sources.completeRefresh(repository.id, query.queryRevision, listOf(source()), 5))
    }

    @Test
    fun `late public session snapshots cannot recreate removed revision state after reinstall`() {
        val database = PersistenceFixture(directory.resolve("late-state.sqlite"))
        database.installFixtureSource()
        val storage = SourceRepositories(database)
        val queue = BusinessRepositories(database)
        val session = SourceSession("old-session", "source", 1, 1, "ACTIVE", "fixture-a")
        queue.saveSession(session)
        val installation = storage.installation("source")!!
        val remove =
            SourceLifecycleOperation(
                "remove",
                "source",
                SourceOperationKind.UNINSTALL,
                SourceOperationPhase.REMOVING,
                "fixture-a",
                null,
                null,
                null,
                null,
                1,
                1,
            )
        assertTrue(storage.beginOperation(remove))
        assertTrue(storage.completeRemoval(remove.copy(phase = SourceOperationPhase.SUCCEEDED, revision = 2)))
        assertTrue(queue.sessions().isEmpty())
        assertTrue(storage.createInstallation(installation.copy(revision = "reinstalled")))
        queue.saveSession(session.copy(revision = 10))
        queue.saveIntervention(
            Intervention(
                "old-intervention",
                session.id,
                "source",
                "WAITING_FOR_HUMAN",
                "challenge",
                listOf("old-work"),
                1,
                1,
                sourceRevision = "fixture-a",
            ),
        )
        assertTrue(queue.sessions().isEmpty())
        assertTrue(queue.interventions().isEmpty())
        queue.saveSession(session.copy(id = "new-session", sourceRevision = "reinstalled"))
        assertEquals("reinstalled", queue.sessions().single().sourceRevision)
    }
}
