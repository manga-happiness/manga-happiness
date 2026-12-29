package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.SourceRepositoryDistribution
import app.mangahappiness.application.models.AutomaticSourceUpdates
import app.mangahappiness.application.models.RepositoryCatalog
import app.mangahappiness.application.models.RepositoryIndexDocument
import app.mangahappiness.application.services.AutomaticSourceUpdateService
import app.mangahappiness.application.services.SourceLifecycleService
import app.mangahappiness.application.services.SourceRepositoryService
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.RepositoryHeaderStore
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class AutomaticSourceUpdateTest {
    @TempDir lateinit var directory: Path

    /** What each index lists right now, by index URL; a missing URL fails as unreachable. */
    private val indexes = mutableMapOf<String, List<AvailableSource>>()
    private var downloading = emptyList<DownloadJob>()
    private var time = 1_800_000_000_000L

    private val distribution =
        object : SourceRepositoryDistribution {
            override fun normalizeIndexUrl(url: String) = url

            override fun validateHeaders(headers: List<RepositoryHeader>) = headers

            override fun index(
                url: String,
                headers: List<RepositoryHeader>,
            ) = RepositoryIndexDocument(
                RepositoryCatalog("Index", indexes[url] ?: throw DistributionFailure("HTTP_ERROR", "unreachable")),
                "{}",
            )
        }

    private val headers =
        object : RepositoryHeaderStore {
            override fun headers(url: String) = emptyList<RepositoryHeader>()

            override fun replace(
                url: String,
                headers: List<RepositoryHeader>,
            ) = Unit
        }

    private fun offer(
        version: String,
        hash: String = "b",
        id: String = "source",
        compatible: Boolean = true,
    ) = AvailableSource(
        SourceDescriptor(id, "Controlled", "pt-br", version, emptyMap()),
        1,
        1,
        hash.repeat(64),
        10,
        compatible,
        if (compatible) null else "INCOMPATIBLE_SOURCE",
        false,
        SourcePackageReference("{}"),
    )

    private inner class Fixture {
        private val database = PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource() }
        val storage = SourceRepositories(database)
        val runtime = SourceLifecycleRecoveryTest.ControlledPackages(offer("1.1.0"))
        private val queue =
            object : QueueStore by BusinessRepositories(database) {
                override fun unfinished() = downloading
            }
        val repositories =
            SourceRepositoryService(storage, distribution, headers, {
                storage
                    .installation(it)
                    ?.source
                    ?.descriptor
                    ?.version
            })
        val lifecycle = SourceLifecycleService(storage, storage, runtime, queue, ControlledPackageStore, now = { time })
        val updates = AutomaticSourceUpdateService(repositories, storage, queue, lifecycle)

        /** The repository the fixture source was installed from. */
        val origin = repositories.register(ORIGIN)

        init {
            val installed = storage.installation("source")!!
            storage.replaceInstallation(
                installed.copy(repositoryId = origin.id, originUrl = origin.url, originKind = SourceOriginKind.REPOSITORY),
                installed.revision,
            )
        }

        fun version() =
            storage
                .installation("source")!!
                .source.descriptor.version

        fun settle() = repeat(4) { lifecycle.reconcile() }
    }

    @Test
    fun `updates an installed source to the version of its own repository and installs nothing`() {
        val fixture = Fixture()
        indexes[ORIGIN] = listOf(offer("1.1.0"), offer("1.0.0", id = "other"))
        indexes[FOREIGN] = listOf(offer("2.0.0", "c"))
        fixture.repositories.register(FOREIGN)
        fixture.repositories.refreshAll()

        assertEquals(AutomaticSourceUpdates(1, false), fixture.updates.start())
        // The open operation is not started twice.
        assertEquals(AutomaticSourceUpdates(0, false), fixture.updates.start())
        fixture.settle()

        val operation = fixture.lifecycle.operations().single()
        assertEquals(SourceOperationKind.UPDATE, operation.kind)
        assertEquals(SourceOperationPhase.SUCCEEDED, operation.phase)
        assertEquals("1.1.0", fixture.version())
        assertEquals(listOf("source"), fixture.storage.installations().map { it.sourceId })
        assertEquals(AutomaticSourceUpdates(0, false), fixture.updates.start())
    }

    @Test
    fun `a source with unfinished downloads waits without blocking new ones`() {
        val fixture = Fixture()
        indexes[ORIGIN] = listOf(offer("1.1.0"))
        fixture.repositories.refreshAll()
        downloading =
            listOf(
                DownloadJob(
                    "job",
                    "source",
                    "manga",
                    "chapter",
                    "Title",
                    "Chapter",
                    SourceReference("source", "chapter", "{}"),
                    DownloadSettings().outputOptions(),
                    createdAt = 1,
                    updatedAt = 1,
                ),
            )

        assertEquals(AutomaticSourceUpdates(0, true), fixture.updates.start())
        assertTrue(fixture.storage.barriers().isEmpty())
        assertTrue(fixture.lifecycle.operations().isEmpty())

        downloading = emptyList()
        assertEquals(AutomaticSourceUpdates(1, false), fixture.updates.start())
    }

    @Test
    fun `leaves out an incompatible version and a repository whose latest query failed`() {
        val fixture = Fixture()
        indexes[ORIGIN] = listOf(offer("1.1.0", compatible = false))
        fixture.repositories.refreshAll()
        assertEquals(AutomaticSourceUpdates(0, false), fixture.updates.start())

        indexes[ORIGIN] = listOf(offer("1.1.0"))
        fixture.repositories.refreshAll()
        indexes.remove(ORIGIN)
        fixture.repositories.refreshAll()
        assertEquals(AutomaticSourceUpdates(0, false), fixture.updates.start())
        assertTrue(fixture.lifecycle.operations().isEmpty())
    }

    @Test
    fun `a version that failed or was cancelled is not tried again by itself, but a newer one is`() {
        val fixture = Fixture()
        indexes[ORIGIN] = listOf(offer("1.1.0"))
        fixture.repositories.refreshAll()
        fixture.runtime.failPreparation = true
        assertEquals(1, fixture.updates.start().started)
        fixture.settle()
        assertEquals(
            SourceOperationPhase.FAILED,
            fixture.lifecycle
                .operations()
                .single()
                .phase,
        )
        assertEquals(AutomaticSourceUpdates(0, false), fixture.updates.start())

        indexes[ORIGIN] = listOf(offer("1.2.0", "c"))
        fixture.repositories.refreshAll()
        assertEquals(1, fixture.updates.start().started)
        val open = fixture.lifecycle.operations().single { !it.phase.terminal }
        fixture.lifecycle.cancel(open.id, open.revision)
        fixture.settle()
        assertEquals(SourceOperationPhase.CANCELLED, fixture.lifecycle.operation(open.id).phase)
        assertEquals(AutomaticSourceUpdates(0, false), fixture.updates.start())
        assertEquals("1.0.0", fixture.version())
    }

    @Test
    fun `a cancelled version a person installed afterwards is no longer refused`() {
        val fixture = Fixture()
        indexes[ORIGIN] = listOf(offer("1.1.0"))
        fixture.repositories.refreshAll()
        fixture.updates.start()
        val cancelled = fixture.lifecycle.operations().single()
        fixture.lifecycle.cancel(cancelled.id, cancelled.revision)
        fixture.settle()
        assertEquals(0, fixture.updates.start().started)

        val installed = fixture.storage.installation("source")!!
        val offered = fixture.repositories.offers().single()
        time++
        fixture.lifecycle.update("source", installed.revision, offered.id, offered.catalogRevision, "manual")
        fixture.settle()
        assertEquals("1.1.0", fixture.version())

        // The person went back to the older version, and the repository offers 1.1.0 once more.
        val current = fixture.storage.installation("source")!!
        fixture.storage.replaceInstallation(current.copy(source = offer("1.0.0", "a")), current.revision)
        fixture.repositories.refreshAll()
        assertEquals(1, fixture.updates.start().started)
    }

    private companion object {
        const val ORIGIN = "https://origin.test/index.json"
        const val FOREIGN = "https://foreign.test/index.json"
    }
}
