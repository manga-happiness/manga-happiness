package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.services.DownloadAdmissionService
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.tables.AttemptsTable
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class DownloadAdmissionServiceTest {
    @TempDir lateinit var directory: Path

    private fun prepare(
        repository: BusinessRepositories,
        source: String,
        chapter: String,
    ): DownloadJob {
        fun reference(id: String) = SourceReference(source, id, """{"id":"$id"}""")
        return DownloadService(repository, repository, repository)
            .submit(
                Manga(reference("manga"), "Title"),
                listOf(Chapter(reference(chapter), "manga", chapter)),
                sourceRevision = "fixture-a",
            ).single()
    }

    private fun pagesReady(
        repository: BusinessRepositories,
        job: DownloadJob,
    ) {
        repository.replacePages(
            job.id,
            (0..5).map {
                val reference = SourceReference(job.sourceId, "${job.chapterId}:$it", "{}")
                DownloadPage(job.id, reference.id, it, reference)
            },
        )
        assertTrue(repository.updateJob(repository.job(job.id)!!.copy(status = JobStatus.DOWNLOADING)))
    }

    @Test
    fun `presentation predicts the next admission without advancing source rotation`() {
        val repository =
            BusinessRepositories(
                PersistenceFixture(directory.resolve("projection.sqlite")).also { db ->
                    listOf("a", "b", "c", "d").forEach { db.installFixtureSource(it) }
                },
            )
        repository.saveSettings(DownloadSettings(maxSources = 1))
        val a = prepare(repository, "a", "one")
        val b = prepare(repository, "b", "one")
        val c = prepare(repository, "c", "one")
        val d = prepare(repository, "d", "one")
        val admission = DownloadAdmissionService(repository, repository, "process", now = { 100 })
        assertEquals(
            a.id,
            admission
                .admit(setOf("b", "c", "d"))
                .chapters
                .single()
                .id,
        )
        assertTrue(repository.updateJob(d.copy(nextAttemptAt = 1000)))
        val a2 = prepare(repository, "a", "two")
        val order = admission.presentationOrder(repository.snapshot(), setOf("c")).map { it.id }
        assertEquals(listOf(a.id, b.id, a2.id), order.take(3))
        assertEquals(setOf(c.id, d.id), order.drop(3).toSet())
        assertEquals(JobStatus.QUEUED, repository.job(b.id)?.status)
        DownloadService(repository, repository, repository).cancel(a.id)
        assertEquals(
            b.id,
            admission
                .admit(setOf("c"))
                .chapters
                .single()
                .id,
        )
    }

    @Test
    fun `two sources share four durable page slots and reductions preserve active transfers`() {
        val database =
            PersistenceFixture(directory.resolve("queue.sqlite")).also { db ->
                listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
            }
        val repository = BusinessRepositories(database)
        val a = prepare(repository, "a", "one")
        prepare(repository, "a", "two")
        val b = prepare(repository, "b", "one")
        val c = prepare(repository, "c", "one")
        val admission = DownloadAdmissionService(repository, repository, "process")
        assertEquals(
            setOf(a.id, b.id),
            admission
                .admit()
                .chapters
                .map { it.id }
                .toSet(),
        )
        assertTrue(repository.job(a.id)!!.operationId != null)
        pagesReady(repository, a)
        pagesReady(repository, b)
        val batch = admission.admit()
        assertEquals(4, batch.pages.size)
        assertEquals(mapOf("a" to 2, "b" to 2), batch.pages.groupingBy { it.reference.sourceId }.eachCount())
        assertEquals(4L, database.persistence.db.read { AttemptsTable.selectAll().count() })
        assertTrue(batch.pages.all { it.leaseOwner == "process" && it.operationId != null })
        assertTrue(admission.admit().pages.isEmpty())
        repository.saveSettings(DownloadSettings(maxSources = 1, maxPages = 1))
        assertTrue(admission.admit().pages.isEmpty())
        assertEquals(
            4,
            repository
                .snapshot()
                .pages.values
                .flatten()
                .count { it.status == PageStatus.ADMITTED },
        )
        batch.pages.forEach { repository.updatePage(it.copy(status = PageStatus.COMPLETE)) }
        repository.saveSettings(DownloadSettings(maxSources = 2, maxPages = 4))
        val next = admission.admit(blockedSources = setOf("a"))
        assertTrue(next.pages.none { it.reference.sourceId == "a" })
        assertTrue(next.chapters.any { it.id == c.id })
        assertEquals(JobStatus.QUEUED, repository.jobs().first { it.sourceId == "a" && it.chapterId == "two" }.status)
    }

    @Test
    fun `reduced limits drain existing transfers and resume fairly without increasing limits again`() {
        val repository =
            BusinessRepositories(
                PersistenceFixture(directory.resolve("reduced.sqlite")).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            )
        val a = prepare(repository, "a", "one")
        val b = prepare(repository, "b", "one")
        val c = prepare(repository, "c", "one")
        val admission = DownloadAdmissionService(repository, repository, "process")
        admission.admit()
        pagesReady(repository, a)
        pagesReady(repository, b)
        val active = admission.admit().pages
        assertEquals(4, active.size)
        repository.saveSettings(DownloadSettings(maxSources = 1, maxPages = 1))
        assertTrue(admission.admit().pages.isEmpty())
        active.forEach { repository.updatePage(it.copy(status = PageStatus.COMPLETE)) }
        val order = mutableListOf<String>()
        repeat(8) {
            val page = admission.admit().pages.single()
            order += page.reference.sourceId
            repository.updatePage(page.copy(status = PageStatus.COMPLETE))
        }
        assertEquals(4, order.count { it == "a" })
        assertEquals(4, order.count { it == "b" })
        assertTrue(order.zipWithNext().all { (first, second) -> first != second })
        assertEquals(JobStatus.QUEUED, repository.job(c.id)!!.status)
    }

    @Test
    fun `single page budget rotates sources and stale paused admissions are rejected`() {
        val repository =
            BusinessRepositories(
                PersistenceFixture(directory.resolve("queue.sqlite")).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            )
        val a = prepare(repository, "a", "one")
        val b = prepare(repository, "b", "one")
        val admission = DownloadAdmissionService(repository, repository, "process")
        admission.admit()
        pagesReady(repository, a)
        pagesReady(repository, b)
        repository.saveSettings(DownloadSettings(maxPages = 1))
        val first = admission.admit().pages.single()
        repository.updatePage(first.copy(status = PageStatus.COMPLETE))
        val second = admission.admit().pages.single()
        assertTrue(first.reference.sourceId != second.reference.sourceId)
        val job = repository.job(a.id)!!
        DownloadService(repository, repository, repository).pause(a.id)
        val pending = repository.pages(a.id).first { it.status == PageStatus.PENDING }
        assertEquals(
            false,
            repository.admitPage(
                pending.copy(status = PageStatus.ADMITTED, operationId = "stale", leaseOwner = "p", leaseExpiresAt = 1234),
                job.revision,
            ),
        )
    }
}
