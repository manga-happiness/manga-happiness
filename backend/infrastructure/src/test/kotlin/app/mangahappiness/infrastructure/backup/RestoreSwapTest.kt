package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RestoreReport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The startup swap: nothing without a complete marker, and every step can be interrupted and resumed. */
class RestoreSwapTest {
    @TempDir lateinit var directory: Path

    private val restore get() = directory.resolve("restore")
    private val database get() = directory.resolve("business.sqlite")
    private val library get() = directory.resolve("downloads/library")
    private val report = RestoreReport(1, listOf("pt.a"), emptyList(), listOf("Obra"), emptyList(), emptyList(), 1, 1, emptyList())

    private fun prepare(): Path {
        Files.createDirectories(restore)
        Files.writeString(database, "old")
        Files.writeString(database.resolveSibling("business.sqlite-wal"), "old wal")
        Files.writeString(restore.resolve(RestoreSwap.INCOMING), "new")
        val output = Files.createDirectories(library.resolve("manga-obra-1234/chapter-1-job-1"))
        Files.writeString(output.resolve("001.png"), "image")
        Files.writeString(output.resolve("manifest.json"), """{"version":1,"downloadId":"job-1"}""")
        val kept = Files.createDirectories(library.resolve("manga-obra-1234/chapter-2-job-2"))
        Files.writeString(kept.resolve("001.png"), "image")
        val outside = Files.createDirectories(directory.resolve("elsewhere/chapter-3-job-3"))
        Files.writeString(
            restore.resolve(RestoreSwap.MARKER),
            RestoreSwap.marker(RestoreSwap.Kind.RESTORE, listOf(output.toString(), outside.toString()), report),
        )
        return output
    }

    private fun assertSwapped(output: Path) {
        assertEquals("new", Files.readString(database))
        assertFalse(Files.exists(database.resolveSibling("business.sqlite-wal")))
        assertFalse(Files.exists(output), "the excluded output is deleted")
        assertTrue(Files.exists(library.resolve("manga-obra-1234/chapter-2-job-2")), "other outputs stay")
        assertTrue(Files.exists(directory.resolve("elsewhere/chapter-3-job-3")), "nothing outside the library is deleted")
        assertTrue(Files.exists(restore.resolve(RestoreSwap.REPORT)))
        assertFalse(Files.exists(restore.resolve(RestoreSwap.MARKER)))
        assertFalse(Files.exists(restore.resolve(RestoreSwap.INCOMING)))
    }

    @Test
    fun `an output with metadata added after restore planning is kept`() {
        val output = prepare()
        Files.writeString(output.resolve("ComicInfo.xml"), "<ComicInfo/>")
        assertTrue(RestoreSwap.applyPending(restore, database, library))
        assertTrue(Files.exists(output.resolve("ComicInfo.xml")))
    }

    @Test
    fun `without a marker or with an incomplete one nothing is swapped`() {
        Files.createDirectories(restore)
        Files.writeString(database, "old")
        Files.writeString(restore.resolve(RestoreSwap.INCOMING), "new")
        assertFalse(RestoreSwap.applyPending(restore, database, library))
        assertEquals("old", Files.readString(database))
        Files.writeString(restore.resolve(RestoreSwap.MARKER), """{"kind":"RESTORE","deletions":[],"report":"{}","complete":false}""")
        assertFalse(RestoreSwap.applyPending(restore, database, library))
        assertEquals("old", Files.readString(database))
    }

    @Test
    fun `an interruption at any step is resumed by the next start`() {
        for (interrupted in listOf("swap", "deletions", "report", "marker")) {
            Files
                .walk(directory)
                .use { paths ->
                    paths.sorted(Comparator.reverseOrder()).filter { it != directory }.toList()
                }.forEach(Files::delete)
            val output = prepare()
            assertThrows<IllegalStateException> {
                RestoreSwap.applyPending(restore, database, library) { step -> check(step != interrupted) { "stopped at $step" } }
            }
            assertTrue(Files.exists(restore.resolve(RestoreSwap.MARKER)), "the marker stays until the last step")
            assertTrue(RestoreSwap.applyPending(restore, database, library))
            assertSwapped(output)
            assertEquals(
                listOf("Obra"),
                RestoreSessionFile.decodeReport(Files.readString(restore.resolve(RestoreSwap.REPORT))).worksRestored,
            )
        }
    }
}
