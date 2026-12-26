package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.infrastructure.storage.RewriteFixture.Companion.toJpeg
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * A stop at each point of a swap, taken as a copy of the whole download folder at that instant (what
 * a killed process leaves on disk), then the startup recovery on that copy.
 */
@WithPersistence
class ChapterOutputRewriteRecoveryTest {
    @TempDir lateinit var directory: Path
    private val fixture by lazy { RewriteFixture(directory) }

    /** Rewrites [chapter] to JPEG, stopping (copying the download folder) at each step of the swap. */
    private fun stops(chapter: DownloadedChapter): Map<RewriteStep, Path> {
        val stops = linkedMapOf<RewriteStep, Path>()
        fixture
            .rewriter(reached = { step -> stops[step] = fixture.stop(directory.resolve("stop-${chapter.id}-${step.name}")) })
            .rewrite(chapter, toJpeg()) { false }
        return stops
    }

    @Test
    fun `a folder swap stopped at any point is completed or undone at startup and leaves no temporary copy`() {
        val chapter = fixture.download("folder", cbz = false)
        val original = fixture.names(chapter)
        val stops = stops(chapter)
        val converted = fixture.names(chapter)
        assertEquals(original.map { it.replace(".png", ".jpg") }, converted)
        assertEquals(
            listOf(RewriteStep.GUARDED, RewriteStep.CHECKED, RewriteStep.MARKER_WRITTEN, RewriteStep.ORIGINAL_MOVED, RewriteStep.REPLACED),
            stops.keys.toList(),
        )
        // Before the marker (and before the first rename) the original stays; after the first rename the new output wins.
        val expected =
            mapOf(
                RewriteStep.GUARDED to original,
                RewriteStep.CHECKED to original,
                RewriteStep.MARKER_WRITTEN to original,
                RewriteStep.ORIGINAL_MOVED to converted,
                RewriteStep.REPLACED to converted,
            )
        for ((step, root) in stops) {
            assertEquals(step != RewriteStep.ORIGINAL_MOVED, Files.exists(fixture.output(chapter, root)), step.name)
            assertFalse(fixture.leftovers(root).isEmpty(), step.name)
            val recovery = fixture.rewriter(root).recover()
            assertEquals(if (step == RewriteStep.ORIGINAL_MOVED) 1 else 0, recovery.completed, step.name)
            assertEquals(0, recovery.undone, step.name)
            assertEquals(if (step == RewriteStep.ORIGINAL_MOVED) 0 else 1, recovery.discarded, step.name)
            assertTrue(recovery.kept.isEmpty(), step.name)
            assertEquals(expected.getValue(step), fixture.names(chapter, root), step.name)
            assertEquals(3, fixture.served(chapter, root)?.size, step.name)
            assertTrue(fixture.leftovers(root).isEmpty(), step.name)
            // A second start finds nothing more to do.
            assertEquals(OutputRewriteRecovery(0, 0, 0, emptyMap()), fixture.rewriter(root).recover())
        }
    }

    @Test
    fun `between the renames an invalid new output puts the original back, and a deleted chapter leaves nothing`() {
        val chapter = fixture.download("between", cbz = false)
        val original = fixture.names(chapter)
        val corrupted = stops(chapter).getValue(RewriteStep.ORIGINAL_MOVED)
        val work = corrupted.resolve("staging/.processing/rewrite-${chapter.id}")
        Files.delete(Files.list(work.resolve("new")).use { list -> list.toList().first { it.fileName.toString().endsWith(".jpg") } })
        val recovery = fixture.rewriter(corrupted).recover()
        assertEquals(1, recovery.undone)
        assertEquals(original, fixture.names(chapter, corrupted))
        assertEquals(3, fixture.served(chapter, corrupted)?.size)
        assertTrue(fixture.leftovers(corrupted).isEmpty())

        // The same stop for a chapter whose record is gone (deleted or replaced): its files go with it.
        val gone = fixture.download("deleted", cbz = false)
        val root = stops(gone).getValue(RewriteStep.ORIGINAL_MOVED)
        val outcome = fixture.rewriter(root, records = { null }).recover()
        assertEquals(1, outcome.discarded)
        assertFalse(Files.exists(fixture.output(gone, root)))
        assertTrue(fixture.leftovers(root).isEmpty())
    }

    @Test
    fun `a CBZ stopped before its swap keeps the original`() {
        val chapter = fixture.download("archive", cbz = true)
        val original = Files.readAllBytes(fixture.output(chapter))
        val stops = stops(chapter)
        // A CBZ is swapped by one atomic move: no marker, and only the steps before it.
        assertEquals(listOf(RewriteStep.GUARDED, RewriteStep.CHECKED), stops.keys.toList())
        val root = stops.getValue(RewriteStep.CHECKED)
        assertTrue(Files.exists(root.resolve("staging/.processing/rewrite-${chapter.id}/new.cbz")))
        val recovery = fixture.rewriter(root).recover()
        assertEquals(1, recovery.discarded)
        assertTrue(original.contentEquals(Files.readAllBytes(fixture.output(chapter, root))))
        assertEquals(3, fixture.served(chapter, root)?.size)
        assertTrue(fixture.leftovers(root).isEmpty())
    }

    @Test
    fun `what a stop of an earlier version left in its work place is settled there, and the place goes away`() {
        fun previous(root: Path): Path = root.resolve(".processing").also { Files.move(root.resolve("staging/.processing"), it) }
        val chapter = fixture.download("earlier", cbz = false)
        val root = stops(chapter).getValue(RewriteStep.ORIGINAL_MOVED)
        val place = previous(root)
        // The unfinished output of a download is built again from its pages, which are in the staging folder.
        Files.write(Files.createDirectories(place.resolve("job-a/images")).resolve("000000__000000.png"), ByteArray(10))
        assertEquals(OutputRewriteRecovery(1, 0, 0, emptyMap()), fixture.rewriter(root).recover())
        assertEquals(3, fixture.served(chapter, root)?.size)
        assertFalse(Files.exists(place))

        // One that needs a person stays there, and no rewrite of the chapter starts over it.
        val kept = fixture.download("kept", cbz = false)
        val work = Files.createDirectories(fixture.downloads.resolve(".processing/rewrite-${kept.id}"))
        Files.createDirectory(work.resolve("old"))
        val aside = fixture.output(kept).resolveSibling("aside")
        Files.move(fixture.output(kept), aside)
        assertEquals(mapOf(kept.id to "ORIGINAL_WITHOUT_MARKER"), fixture.rewriter().recover().kept)
        Files.move(aside, work.resolve("old/output"))
        assertTrue(Files.isDirectory(work.resolve("old")))
        assertThrows(FileFailure::class.java) { fixture.rewriter().rewrite(kept, toJpeg()) { false } }
        assertTrue(Files.exists(work.resolve("old/output")))
    }

    @Test
    fun `an original without a marker is never discarded`() {
        val chapter = fixture.download("unmarked", cbz = false)
        val root = fixture.stop(directory.resolve("unmarked"))
        val work = Files.createDirectories(root.resolve("staging/.processing/rewrite-${chapter.id}"))
        Files.move(fixture.output(chapter, root), work.resolve("old"))
        val recovery = fixture.rewriter(root).recover()
        assertEquals(mapOf(chapter.id to "ORIGINAL_WITHOUT_MARKER"), recovery.kept)
        assertEquals(0, recovery.discarded)
        assertTrue(Files.isDirectory(work.resolve("old")))
        assertEquals(listOf("rewrite-${chapter.id}"), fixture.leftovers(root))
    }

    @Test
    fun `a swap that could not be undone in the process is settled before the next rewrite of the chapter`() {
        val chapter = fixture.download("stranded", cbz = false)
        // The process survives a failure between the renames that also prevents putting the original back.
        val failing = fixture.rewriter(reached = { if (it == RewriteStep.ORIGINAL_MOVED) throw IllegalStateException("disk gone") })
        assertThrows(IllegalStateException::class.java) { failing.rewrite(chapter, toJpeg()) { false } }
        assertFalse(Files.exists(fixture.output(chapter)))
        assertNull(fixture.served(chapter))
        assertEquals(listOf("rewrite-${chapter.id}"), fixture.leftovers())

        // The next rewrite first completes the swap (the new output validates), then finds nothing to convert.
        val again = fixture.rewriter().rewrite(chapter, toJpeg()) { false }
        assertFalse(again.changed)
        assertEquals(3, fixture.served(chapter)?.size)
        assertTrue(fixture.names(chapter).none { it.endsWith(".png") })
        assertTrue(fixture.leftovers().isEmpty())
    }
}
