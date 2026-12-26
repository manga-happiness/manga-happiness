package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.SourceIdentity
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.domain.models.source.session.SolverPageDelivery
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.domain.models.source.session.UserAgentOrigin
import app.mangahappiness.infrastructure.runtime.RunnerHarness
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The backend's copy of the runner sessions over the real runner, across runner processes. */
@WithPersistence
@Timeout(60)
class RuntimeSessionMirrorTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `the session copy follows a restarted runner so identity changes keep their generation`() {
        val fixture = PersistenceFixture(directory.resolve("sessions.sqlite"))
        val repository = BusinessRepositories(fixture)
        val installations = SourceRepositories(fixture)
        RunnerHarness(directory.resolve("runner"), installations).use { runner ->
            runner.install()
            val sources =
                SourceService(
                    runner.runtime,
                    repository,
                    MemoryTransientCatalog(),
                    repository,
                    library = repository,
                    cacheSettings = repository,
                    installations = installations,
                )

            fun copy() = repository.sessions().single()

            // As the session screen does: the expected generation comes from the backend's copy.
            fun configure(userAgent: String) = copy().let { sources.configure(it.id, it.generation, SourceIdentity(userAgent)) }

            // The first runner process opens the session; each identity change advances its generation.
            sources.search("test.kotlin", 1, "Wire", emptyMap())
            sources.refreshState()
            configure("First agent")
            configure("Second agent")
            assertEquals(3, copy().generation)

            // Another runner process restores the session, but numbers its snapshots from 1 again.
            runner.supervisor.restart()
            sources.search("test.kotlin", 1, "Wire again", emptyMap())
            sources.refreshState()
            assertEquals(3, copy().generation)
            assertEquals(4, configure("Third agent").generation)
            sources.refreshState()
            assertEquals(4, copy().generation)
            assertEquals(5, configure("Fourth agent").generation)
            assertEquals(5, copy().generation)
        }
    }

    @Test
    fun `snapshots are ordered by session generation and by revision only within one generation`() {
        val database = PersistenceFixture(directory.resolve("ordering.sqlite")).also { it.installFixtureSource() }
        val queue = BusinessRepositories(database)
        val session = SourceSession("session", "source", 3, 6, "ACTIVE", "fixture-a")
        queue.saveSession(session)

        // Within one generation the revision orders snapshots that arrive out of order.
        queue.saveSession(session.copy(revision = 5, status = "CHALLENGED"))
        assertEquals(session, queue.sessions().single())

        // A newer generation comes from a runner process that counts revisions from 1 again.
        val restarted = session.copy(generation = 4, revision = 1, status = "UNVALIDATED")
        queue.saveSession(restarted)
        assertEquals(restarted, queue.sessions().single())

        // A late snapshot of an older generation never replaces it, whatever its revision.
        queue.saveSession(session.copy(revision = 9))
        assertEquals(restarted, queue.sessions().single())
        val validated = restarted.copy(revision = 2, status = "ACTIVE")
        queue.saveSession(validated)
        assertEquals(validated, queue.sessions().single())
    }

    @Test
    fun `an ended runner delivers no pages and its successor is heard from its first snapshot`() {
        val database = PersistenceFixture(directory.resolve("delivery.sqlite")).also { it.installFixtureSource() }
        val queue = BusinessRepositories(database)
        val delivering =
            SourceSession(
                "session",
                "source",
                3,
                6,
                "UNVALIDATED",
                "fixture-a",
                userAgentOrigin = UserAgentOrigin.SHARED,
                pageDelivery = SolverPageDelivery("trawl", 5_000),
            )
        queue.saveSession(delivering)
        assertEquals(delivering, queue.sessions().single())
        queue.endSessions(setOf("session"))
        assertEquals(delivering, queue.sessions().single())

        queue.endSessions(emptySet())
        assertEquals(delivering.copy(revision = 0, pageDelivery = null), queue.sessions().single())
        val first = delivering.copy(revision = 1, status = "ACTIVE", userAgentOrigin = UserAgentOrigin.SOLVER, pageDelivery = null)
        queue.saveSession(first)
        assertEquals(first, queue.sessions().single())
    }
}
