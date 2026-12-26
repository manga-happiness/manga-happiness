package app.mangahappiness.server.composition

import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class OutputRewriteRecoveryStartupTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `a folder swap stopped between its renames is settled before the backend serves`() {
        val downloads = Files.createDirectories(directory.resolve("downloads")).toRealPath()
        val relative =
            TestServer.start(directory, downloads).use { app ->
                val fixture = ReadingLibraryFixture(app, downloads).also { it.install() }
                fixture.complete("job-swap", "chapter-swap", cbz = false)
                checkNotNull(app.get(DownloadedChapterStore::class.java).downloaded("job-swap")).relativePath
            }
        // The process stopped right after moving the original out of its place, before the new output took it.
        val work = Files.createDirectories(downloads.resolve("staging/.processing/rewrite-job-swap"))
        Files.writeString(work.resolve("swap.json"), """{"version":1,"relativePath":"$relative","state":"SWAPPING"}""")
        Files.move(downloads.resolve(relative), work.resolve("old"))

        TestServer.start(directory, downloads).use { app ->
            assertTrue(Files.isDirectory(downloads.resolve(relative)))
            assertFalse(Files.exists(work))
            val chapter = checkNotNull(app.get(DownloadedChapterStore::class.java).downloaded("job-swap"))
            assertEquals(2, app.get(ChapterOutputReader::class.java).images(chapter)?.size)
        }
    }
}
