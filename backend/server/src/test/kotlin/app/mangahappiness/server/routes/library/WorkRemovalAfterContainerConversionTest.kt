package app.mangahappiness.server.routes.library

import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.OutputRemovalStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import app.mangahappiness.infrastructure.storage.LocalChapterOutputReader
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Work removed after its chapters were converted: the converted outputs are deleted through the
 * output removals recorded from the downloaded chapters' paths, and the cleanup of each job, which
 * looks at the place the job's options give, finds nothing there and deletes nothing else.
 */
@Timeout(120)
class WorkRemovalAfterContainerConversionTest {
    @TempDir lateinit var directory: Path
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath() }

    @Test
    fun `Work removed after its chapters were converted in both directions - the converted outputs are deleted`() {
        TestServer.start(directory, downloads, mapOf("manga.chapter-maintenance-enabled" to "false")).use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1", "ch2" to "2")))
            // The outputs are where the processor promotes them, so each job's cleanup looks at its real place.
            val folder = "manga-Work-${sha256(ReadingLibraryFixture.SOURCE).take(8)}"
            seed.complete("job-1", "ch1", cbz = false, workFolder = folder)
            seed.complete("job-2", "ch2", cbz = true, workFolder = folder)
            val store = app.get(DownloadedChapterStore::class.java)
            val originals = listOf("job-1", "job-2").map { checkNotNull(store.downloaded(it)) }
            assertTrue(originals.all { it.libraryId == work.libraryId })

            // job-1 goes from folder to CBZ and job-2 from CBZ to folder, by the container operation of the server.
            val operation =
                app.components.chapterMaintenance.operations
                    .getValue(ChapterMaintenanceKind.CONTAINER)
            for (original in originals) {
                val target = if (original.cbz) OutputFormat.FOLDER else OutputFormat.CBZ
                val task = ChapterMaintenanceTask.Container(target)
                val run = ChapterMaintenanceRun("run-${original.id}", task, emptyList(), ChapterMaintenanceState.RUNNING, 1, 0, 0, 0, 1, 1)
                operation.apply(run, original, { _, _ -> }, { false })
            }
            val converted = originals.map { checkNotNull(store.downloaded(it.id)) }
            assertEquals(listOf(OutputFormat.CBZ, OutputFormat.FOLDER), converted.map { it.format })
            assertEquals("${originals[0].relativePath}.cbz", converted[0].relativePath)
            assertEquals(originals[1].relativePath.removeSuffix(".cbz"), converted[1].relativePath)
            for (original in originals) {
                assertFalse(Files.exists(downloads.resolve(original.relativePath)), "nothing left at ${original.id}'s old place")
            }

            // The cleanup of each job looks at the place its options give, which the conversion emptied: it deletes nothing.
            val queue = app.get(QueueStore::class.java)
            for (original in originals) {
                app.components.downloads.chapterProcessor
                    .cleanForLibraryRemoval(checkNotNull(queue.job(original.id)))
            }
            for (chapter in converted) assertTrue(served(chapter), "${chapter.id} is still served")

            val removed = call(app, "/api/library/${ReadingLibraryFixture.SOURCE}/manga", admin, "DELETE")
            assertEquals(204, removed.statusCode(), String(removed.body()))
            for (chapter in converted) assertNull(store.downloaded(chapter.id))
            // The converted outputs were recorded for removal from the downloaded chapters' paths.
            val removals = app.get(OutputRemovalStore::class.java)
            val recorded = removals.removals().map { it.downloadId to it.relativePath }.toSet()
            for (chapter in converted) {
                assertTrue(chapter.id to chapter.relativePath in recorded, recorded.toString())
                assertTrue(Files.exists(downloads.resolve(chapter.relativePath)), "deleted only by the recorded removal")
            }
            app.components.downloads.outputRemovals
                .run()
            for (chapter in converted) {
                assertFalse(
                    Files.exists(downloads.resolve(chapter.relativePath)),
                    "${chapter.id}'s converted output is gone",
                )
            }
            for (original in originals) assertFalse(Files.exists(downloads.resolve(original.relativePath)))
            assertTrue(removals.removals().isEmpty())
        }
    }

    private fun served(chapter: DownloadedChapter): Boolean = LocalChapterOutputReader(downloads).images(chapter)?.size == 2

    private fun call(
        app: TestServer,
        path: String,
        cookie: String,
        method: String,
    ): HttpResponse<ByteArray> =
        HttpClient.newHttpClient().send(
            HttpRequest
                .newBuilder(URI(app.base + path))
                .header("Cookie", cookie)
                .header("Origin", app.base)
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )

    private fun sha256(value: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))
}
