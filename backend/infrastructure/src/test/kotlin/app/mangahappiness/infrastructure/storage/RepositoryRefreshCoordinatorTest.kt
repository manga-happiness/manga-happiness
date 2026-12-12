package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.SourceRepositoryDistribution
import app.mangahappiness.application.models.RepositoryCatalog
import app.mangahappiness.application.models.RepositoryIndexDocument
import app.mangahappiness.application.services.RepositoryRefreshCoordinator
import app.mangahappiness.application.services.SourceRepositoryService
import app.mangahappiness.application.stores.RepositoryHeaderStore
import app.mangahappiness.application.stores.RepositoryRefreshStore
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshOrigin
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshRun
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshSettings
import app.mangahappiness.domain.models.source.repository.RepositoryStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@WithPersistence
class RepositoryRefreshCoordinatorTest {
    @TempDir lateinit var directory: Path
    private var time = 1_800_000_000_000L
    private val hour = 3_600_000L

    /** Source versions each index lists right now, by index URL; a missing URL fails as unreachable. */
    private val indexes = mutableMapOf<String, Map<String, String>>()

    @Volatile private var gate: CountDownLatch? = null

    private val distribution =
        object : SourceRepositoryDistribution {
            override fun normalizeIndexUrl(url: String) = url

            override fun validateHeaders(headers: List<RepositoryHeader>) = headers

            override fun index(
                url: String,
                headers: List<RepositoryHeader>,
            ): RepositoryIndexDocument {
                gate?.await(10, TimeUnit.SECONDS)
                val sources = indexes[url] ?: throw DistributionFailure("HTTP_ERROR", "unreachable")
                return RepositoryIndexDocument(RepositoryCatalog("Index", sources.map { (id, version) -> offer(id, version) }), "{}")
            }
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
        id: String,
        version: String,
    ) = AvailableSource(
        SourceDescriptor(id, id, "pt-BR", version, emptyMap()),
        1,
        1,
        "a".repeat(64),
        10,
        true,
        null,
        false,
        SourcePackageReference("""{"id":"$id","version":"$version"}"""),
    )

    private fun fixture(
        installed: Map<String, String> = emptyMap(),
    ): Triple<RepositoryRefreshCoordinator, SourceRepositoryService, RepositoryRefreshStore> {
        val database = PersistenceFixture(directory.resolve("business.sqlite"))
        val store = database.bean<RepositoryRefreshStore>()
        val repositories = SourceRepositoryService(SourceRepositories(database), distribution, headers, installed::get, now = { time })
        return Triple(RepositoryRefreshCoordinator(store, repositories, now = { time }), repositories, store)
    }

    private fun RepositoryRefreshCoordinator.awaitLatest(): RepositoryRefreshRun {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (running() != null) {
            check(System.nanoTime() < deadline) { "refresh did not finish" }
            Thread.sleep(10)
        }
        return checkNotNull(latest())
    }

    @Test
    fun `the schedule starts daily, runs at once and then waits its interval, keeping each failing catalog`() {
        val (coordinator, repositories, store) = fixture(installed = mapOf("pt.taosect" to "1.0.0"))
        indexes["https://one.test/index.json"] = mapOf("pt.taosect" to "1.1.0", "pt.mangaflix" to "1.0.0")
        val one = repositories.register("https://one.test/index.json")
        val two = repositories.register("https://two.test/index.json")

        assertEquals(24, coordinator.settings().intervalHours)
        assertEquals(time, coordinator.nextScheduledAt())
        assertNull(coordinator.latest())

        coordinator.tick()
        val first = coordinator.awaitLatest()
        assertEquals(RepositoryRefreshRun(RepositoryRefreshOrigin.SCHEDULED, time, time, 1, 1, 1), first)
        assertEquals(time, store.lastScheduledAt())
        assertEquals(time + 24 * hour, coordinator.nextScheduledAt())
        val byId = repositories.repositories().associateBy { it.id }
        assertEquals(RepositoryStatus.CURRENT, byId.getValue(one.id).status)
        assertEquals(RepositoryStatus.ERROR, byId.getValue(two.id).status)
        assertEquals(setOf("pt.taosect", "pt.mangaflix"), repositories.offers().map { it.source.descriptor.id }.toSet())

        // Not due yet: nothing runs and the index stays as it was read.
        indexes["https://one.test/index.json"] = mapOf("pt.taosect" to "1.1.0")
        time += 23 * hour
        coordinator.tick()
        assertNull(coordinator.running())
        assertEquals(2, repositories.offers().size)

        time += hour
        coordinator.tick()
        assertEquals(RepositoryRefreshOrigin.SCHEDULED, coordinator.awaitLatest().origin)
        assertEquals(listOf("pt.taosect"), repositories.offers().map { it.source.descriptor.id })
    }

    @Test
    fun `a manual run starts now, never overlaps another and the schedule can be changed or turned off`() {
        val (coordinator, repositories) = fixture()
        indexes["https://one.test/index.json"] = mapOf("pt.taosect" to "1.0.0")
        repositories.register("https://one.test/index.json")
        gate = CountDownLatch(1)

        val started = coordinator.startManual()
        assertEquals(RepositoryRefreshOrigin.MANUAL, started.origin)
        assertEquals(started, coordinator.running())
        assertEquals(
            AutomationFailure.REFRESH_ALREADY_RUNNING,
            assertThrows<AutomationFailure> { coordinator.startManual() }.code,
        )
        // A due scheduled run waits for the manual one instead of overlapping it.
        coordinator.tick()
        gate?.countDown()
        val latest = coordinator.awaitLatest()
        assertEquals(RepositoryRefreshOrigin.MANUAL, latest.origin)
        assertEquals(1, latest.refreshed)
        assertEquals(1, repositories.offers().size)

        assertEquals(168, coordinator.saveSettings(RepositoryRefreshSettings(168)).intervalHours)
        assertEquals(time, coordinator.nextScheduledAt())
        coordinator.saveSettings(RepositoryRefreshSettings(null))
        assertNull(coordinator.nextScheduledAt())
        coordinator.tick()
        assertNull(coordinator.running())
        assertThrows<LibraryRuleViolation> { RepositoryRefreshSettings(5) }
        coordinator.close()
    }
}
