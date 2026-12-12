package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal fun fixtureInstallation(
    id: String = "source",
    revision: String = "fixture-a",
): SourceInstallation {
    val source =
        AvailableSource(
            SourceDescriptor(id, "Controlled", "pt-br", "1.0.0", emptyMap()),
            1,
            1,
            "a".repeat(64),
            1,
            true,
            null,
            false,
            SourcePackageReference("{}"),
        )
    return SourceInstallation(id, revision, SourceOriginKind.LOCAL_BUNDLED, null, null, source, 1)
}

internal fun PersistenceFixture.installFixtureSource(
    id: String = "source",
    revision: String = "fixture-a",
) {
    SourceRepositories(this).createInstallation(fixtureInstallation(id, revision))
}

@WithPersistence
class SourceAdmissionTest {
    @TempDir lateinit var directory: Path

    private fun job(
        id: String,
        source: String = "source",
        revision: String = "fixture-a",
    ) = DownloadJob(
        id,
        source,
        "manga",
        id,
        "Title",
        "Chapter",
        SourceReference(source, id, "{}"),
        OutputOptions(false, false, 100),
        createdAt = 1,
        updatedAt = 1,
        sourceRevision = revision,
    )

    @Test
    fun `concurrent submission and update share one persisted cut and manual retry cannot bypass it`() {
        val database = PersistenceFixture(directory.resolve("race.sqlite"))
        database.installFixtureSource()
        database.installFixtureSource("other")
        val queue = BusinessRepositories(database)
        val storage = SourceRepositories(PersistenceFixture(directory.resolve("race.sqlite")))
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(30) { attempt ->
                val start = CyclicBarrier(2)
                val operation =
                    SourceLifecycleOperation(
                        "update-$attempt",
                        "source",
                        SourceOperationKind.UPDATE,
                        SourceOperationPhase.PREPARING,
                        "fixture-a",
                        "next-$attempt",
                        null,
                        null,
                        null,
                        1,
                        1,
                    )
                val admission =
                    executor.submit<String> {
                        start.await(5, TimeUnit.SECONDS)
                        try {
                            queue.submit(job("job-$attempt"))
                            "ADMITTED"
                        } catch (failure: QueueFailure) {
                            failure.code
                        }
                    }
                val update =
                    executor.submit<Boolean> {
                        start.await(5, TimeUnit.SECONDS)
                        storage.beginOperation(operation)
                    }
                assertTrue(update.get(5, TimeUnit.SECONDS))
                when (admission.get(5, TimeUnit.SECONDS)) {
                    "ADMITTED" -> assertTrue(queue.jobs().any { it.id == "job-$attempt" && !it.status.terminal })
                    "SOURCE_UPDATE_IN_PROGRESS" -> assertFalse(queue.jobs().any { it.id == "job-$attempt" })
                    else -> error("Invalid admission/update race result")
                }
                queue.submit(job("other-$attempt", "other"))
                assertEquals(
                    "SOURCE_UPDATE_IN_PROGRESS",
                    assertThrows(QueueFailure::class.java) { queue.submit(job("blocked-$attempt")) }.code,
                )
                assertTrue(storage.saveOperation(operation.copy(phase = SourceOperationPhase.FAILED, revision = 2), 1))
            }
        } finally {
            executor.shutdownNow()
        }
        val failed = queue.submit(job("manual").copy(status = JobStatus.FAILED))
        val operation =
            SourceLifecycleOperation(
                "retry-gate",
                "source",
                SourceOperationKind.UPDATE,
                SourceOperationPhase.PREPARING,
                "fixture-a",
                "next",
                null,
                null,
                null,
                1,
                1,
            )
        assertTrue(storage.beginOperation(operation))
        assertEquals(
            "SOURCE_UPDATE_IN_PROGRESS",
            assertThrows(QueueFailure::class.java) {
                queue.retryJob(failed.copy(status = JobStatus.QUEUED))
            }.code,
        )
        val reopened = SourceRepositories(PersistenceFixture(directory.resolve("race.sqlite")))
        assertEquals(operation.id, reopened.barrier("source")!!.operationId)
        assertTrue(reopened.saveOperation(operation.copy(phase = SourceOperationPhase.CANCELLED, revision = 2), 1))
        assertTrue(queue.retryJob(failed.copy(status = JobStatus.QUEUED)))
        assertEquals("fixture-a", queue.job(failed.id)!!.sourceRevision)
        assertEquals("STALE_SOURCE_REVISION", assertThrows(QueueFailure::class.java) { queue.submit(job("stale", revision = "old")) }.code)
        assertEquals("SOURCE_NOT_INSTALLED", assertThrows(QueueFailure::class.java) { queue.submit(job("missing", "missing")) }.code)
    }
}
