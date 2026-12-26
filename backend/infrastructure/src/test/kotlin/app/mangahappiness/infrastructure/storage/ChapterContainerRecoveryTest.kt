package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.infrastructure.storage.RewriteFixture.Companion.other
import app.mangahappiness.infrastructure.storage.RewriteFixture.Companion.toJpeg
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * A stop at each point of a container conversion, taken as a copy of the whole download folder and
 * the downloaded chapter at that instant (what a killed process leaves), then the startup recovery
 * on that copy; and the marker a failed deletion of the original leaves for a later settlement.
 */
@WithPersistence
class ChapterContainerRecoveryTest {
    @TempDir lateinit var directory: Path
    private val fixture by lazy { RewriteFixture(directory) }

    /** A stop: the download folder copy and the downloaded chapter as they were. */
    private class Stop(
        val root: Path,
        val record: DownloadedChapter?,
    )

    private var conversions = 0

    /** Converts [chapter] to the other container, stopping (copying the download folder and the record) at each step. */
    private fun stops(chapter: DownloadedChapter): Map<RewriteStep, Stop> {
        val stops = linkedMapOf<RewriteStep, Stop>()
        val run = ++conversions
        val rewriter =
            fixture.rewriter(reached = { step ->
                val root = fixture.stop(directory.resolve("stop-$run-${step.name}"))
                stops[step] = Stop(root, fixture.repository.downloaded(chapter.id))
            })
        fixture.convert(chapter, rewriter)
        return stops
    }

    /** A rewriter whose deletion of an original fails, as when a reader holds one of its files open (Windows). */
    private fun inUse() =
        fixture.rewriter(reached = { if (it == RewriteStep.ORIGINAL_DELETING) throw IllegalStateException("file in use") })

    private fun rewriter(stop: Stop) = fixture.rewriter(stop.root, records = { id -> stop.record?.takeIf { it.id == id } })

    private companion object {
        const val UNREADABLE = "UNREADABLE_CONTAINER_MARKER"
    }

    private fun work(
        root: Path,
        chapter: DownloadedChapter,
    ): Path = root.resolve("staging/.processing/rewrite-${chapter.id}")

    @Test
    fun `a container conversion stopped at any point is completed or undone by the record at startup`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("stopped-$cbz", cbz)
            val original = fixture.snapshot(chapter)
            val stops = stops(chapter)
            val converted = checkNotNull(fixture.repository.downloaded(chapter.id))
            val result = fixture.snapshot(converted)
            assertEquals(
                listOf(
                    RewriteStep.GUARDED,
                    RewriteStep.CHECKED,
                    RewriteStep.CONTAINER_MARKED,
                    RewriteStep.CONTAINER_MOVED,
                    RewriteStep.COMMITTED,
                    RewriteStep.ORIGINAL_DELETING,
                ),
                stops.keys.toList(),
            )
            // Before the marker the work folder is leftovers; with it, the record decides which output stays.
            val expected =
                mapOf(
                    RewriteStep.GUARDED to OutputRewriteRecovery(0, 0, 1, emptyMap()),
                    RewriteStep.CHECKED to OutputRewriteRecovery(0, 0, 1, emptyMap()),
                    RewriteStep.CONTAINER_MARKED to OutputRewriteRecovery(0, 1, 0, emptyMap()),
                    RewriteStep.CONTAINER_MOVED to OutputRewriteRecovery(0, 1, 0, emptyMap()),
                    RewriteStep.COMMITTED to OutputRewriteRecovery(1, 0, 0, emptyMap()),
                    RewriteStep.ORIGINAL_DELETING to OutputRewriteRecovery(1, 0, 0, emptyMap()),
                )
            for ((step, stop) in stops) {
                val name = "$cbz ${step.name}"
                val record = checkNotNull(stop.record)
                val committed = step == RewriteStep.COMMITTED || step == RewriteStep.ORIGINAL_DELETING
                assertEquals(if (committed) converted else chapter, record, name)
                // Between the move and the original's deletion both outputs exist on disk.
                val moved = step == RewriteStep.CONTAINER_MOVED || committed
                assertEquals(moved, Files.exists(fixture.output(converted, stop.root)), name)
                assertFalse(fixture.leftovers(stop.root).isEmpty(), name)

                assertEquals(expected.getValue(step), rewriter(stop).recover(), name)
                // The chapter is served whole from the place its record names, and the other place is empty.
                val served = if (committed) converted else chapter
                val gone = if (committed) chapter else converted
                assertEquals(if (committed) result else original, fixture.snapshot(served, stop.root), name)
                assertEquals(3, fixture.served(served, stop.root)?.size, name)
                assertFalse(Files.exists(fixture.output(gone, stop.root)), name)
                assertTrue(fixture.leftovers(stop.root).isEmpty(), name)
                // A second start finds nothing more to do.
                assertEquals(OutputRewriteRecovery(0, 0, 0, emptyMap()), rewriter(stop).recover(), name)
            }
        }
    }

    @Test
    fun `a stopped conversion of a chapter deleted meanwhile leaves neither output`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("vanished-$cbz", cbz)
            val converted = fixture.counterpart(chapter)
            for (step in listOf(RewriteStep.CONTAINER_MOVED, RewriteStep.COMMITTED)) {
                val root = stops(chapter).getValue(step).root
                assertEquals(OutputRewriteRecovery(0, 0, 1, emptyMap()), fixture.rewriter(root, records = { null }).recover())
                assertFalse(Files.exists(root.resolve(chapter.relativePath)), "$cbz $step")
                assertFalse(Files.exists(root.resolve(converted)), "$cbz $step")
                assertTrue(fixture.leftovers(root).isEmpty())
                // Back to the original container for the next step's stop.
                fixture.convert(checkNotNull(fixture.repository.downloaded(chapter.id)))
            }
        }
    }

    @Test
    fun `Old output cannot be deleted yet and is deleted at startup without ever being served`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("in-use-$cbz", cbz)
            val result = fixture.convert(chapter, inUse())
            assertFalse(result.oldOutputRemoved)
            val moved = checkNotNull(fixture.repository.downloaded(chapter.id))
            assertEquals(result.relativePath, moved.relativePath)
            assertEquals(3, fixture.served(moved)?.size)
            assertTrue(Files.exists(fixture.output(chapter)), "the old output waits")
            assertEquals(listOf("rewrite-${chapter.id}"), fixture.leftovers())

            assertEquals(OutputRewriteRecovery(1, 0, 0, emptyMap()), fixture.rewriter().recover())
            assertFalse(Files.exists(fixture.output(chapter)))
            assertEquals(3, fixture.served(moved)?.size)
            assertTrue(fixture.leftovers().isEmpty())
        }
    }

    @Test
    fun `an old output left by a conversion is deleted before the next rewrite of the chapter`() {
        val chapter = fixture.download("next", cbz = false)
        fixture.convert(chapter, inUse())
        val moved = checkNotNull(fixture.repository.downloaded(chapter.id))
        assertTrue(Files.isDirectory(fixture.output(chapter)))
        // Converting back would find the folder's place occupied, unless the marker is settled first.
        val back = fixture.convert(moved)
        assertTrue(back.oldOutputRemoved)
        assertEquals(chapter.relativePath, checkNotNull(fixture.repository.downloaded(chapter.id)).relativePath)
        assertFalse(Files.exists(fixture.output(moved)))
        assertEquals(3, fixture.served(chapter)?.size)
        assertTrue(fixture.leftovers().isEmpty())

        // The same for an image conversion of the chapter.
        fixture.convert(chapter, inUse())
        assertTrue(fixture.rewriter().rewrite(moved, toJpeg()) { false }.changed)
        assertFalse(Files.exists(fixture.output(chapter)))
        assertTrue(fixture.names(moved).none { it.endsWith(".png") })
        assertTrue(fixture.leftovers().isEmpty())
    }

    @Test
    fun `an unreadable marker or a record at another place keeps everything and is reported`() {
        val chapter = fixture.download("kept", cbz = false)
        val stop = stops(chapter).getValue(RewriteStep.CONTAINER_MOVED)
        val marker = work(stop.root, chapter).resolve("container.json")
        val from = chapter.relativePath
        val to = fixture.counterpart(chapter)
        val elsewhere = "library/manga-other/chapter-x-${chapter.id}"

        fun marker(
            from: String,
            to: String,
            format: String = "CBZ",
            version: Int = 1,
        ) = """{"version":$version,"from":"$from","to":"$to","format":"$format"}"""

        fun listing() = Files.walk(stop.root).use { paths -> paths.toList().map { stop.root.relativize(it).toString() }.sorted() }
        val cases =
            listOf(
                "not json" to UNREADABLE,
                " ".repeat(64 * 1024 + 1) to UNREADABLE,
                marker(from, to, version = 2) to UNREADABLE,
                marker(from, to, format = "ZIP") to UNREADABLE,
                // Places outside the layout of this chapter, or not the two containers of one output.
                marker("library/../$from", to) to UNREADABLE,
                marker("downloads/chapter-c-${chapter.id}", "downloads/chapter-c-${chapter.id}.cbz") to UNREADABLE,
                marker(from.replace(chapter.id, "someone-else"), to.replace(chapter.id, "someone-else")) to UNREADABLE,
                marker(from, "$elsewhere.cbz") to UNREADABLE,
                marker(to, from) to UNREADABLE,
                // Another place of the layout: the record names neither.
                marker(elsewhere, "$elsewhere.cbz") to "UNKNOWN_PLACE",
            )
        for ((content, code) in cases) {
            Files.writeString(marker, content)
            val before = listing()
            assertEquals(OutputRewriteRecovery(0, 0, 0, mapOf(chapter.id to code)), rewriter(stop).recover(), content.take(80))
            assertEquals(before, listing(), content.take(80))
        }

        // A record at another place: neither output is the one it names, so both stay.
        Files.writeString(marker, marker(from, to))
        val moved = checkNotNull(stop.record).copy(relativePath = elsewhere)
        val recovery = fixture.rewriter(stop.root, records = { moved }).recover()
        assertEquals(OutputRewriteRecovery(0, 0, 0, mapOf(chapter.id to "UNKNOWN_PLACE")), recovery)
        assertTrue(Files.isDirectory(fixture.output(chapter, stop.root)))
        assertTrue(Files.isRegularFile(stop.root.resolve(to)))
        assertTrue(Files.exists(marker))
        // With the record back at the original, the same marker is undone.
        assertEquals(OutputRewriteRecovery(0, 1, 0, emptyMap()), rewriter(stop).recover())
        assertFalse(Files.exists(stop.root.resolve(to)))
        assertEquals(3, fixture.served(chapter, stop.root)?.size)
        assertTrue(fixture.leftovers(stop.root).isEmpty())
    }

    @Test
    fun `a marker that cannot be settled stops the next rewrite of the chapter and is never deleted`() {
        val chapter = fixture.download("kept-live", cbz = false)
        val original = fixture.snapshot(chapter)
        val marker = Files.createDirectories(work(fixture.downloads, chapter)).resolve("container.json")
        Files.writeString(marker, "not json")
        for (attempt in listOf<() -> Any>({ fixture.convert(chapter) }, { fixture.rewriter().rewrite(chapter, toJpeg()) { false } })) {
            val failure = assertThrows(FileFailure::class.java) { attempt() }
            assertEquals("UNRESOLVED_REWRITE", failure.code)
            assertEquals("not json", Files.readString(marker))
        }
        assertEquals(chapter, fixture.repository.downloaded(chapter.id))
        assertEquals(original, fixture.snapshot(chapter))
        assertFalse(Files.exists(fixture.downloads.resolve(fixture.counterpart(chapter))))
    }

    @Test
    fun `a work folder with a container marker and an interrupted swap settles both`() {
        val chapter = fixture.download("mixed", cbz = false)
        // A swap (an image conversion) stopped between its renames: the original in old/, the new output in new/.
        val stops = linkedMapOf<RewriteStep, Path>()
        fixture
            .rewriter(reached = { step -> stops[step] = fixture.stop(directory.resolve("mixed-${step.name}")) })
            .rewrite(chapter, toJpeg()) { false }
        val root = stops.getValue(RewriteStep.ORIGINAL_MOVED)
        // Plus a stale container marker for the same chapter, and a CBZ of it at the other place.
        val cbz = fixture.counterpart(chapter)
        Files.writeString(
            work(root, chapter).resolve("container.json"),
            """{"version":1,"from":"${chapter.relativePath}","to":"$cbz","format":"${other(chapter).name}"}""",
        )
        DownloadedOutputs(root).write(chapter.id, cbz = true, relative = cbz)

        val recovery = fixture.rewriter(root, records = { chapter.takeIf { c -> c.id == it } }).recover()
        // The record names the folder: the CBZ goes (the conversion is undone) and the swap completes.
        assertEquals(OutputRewriteRecovery(1, 0, 0, emptyMap()), recovery)
        assertFalse(Files.exists(root.resolve(cbz)))
        assertTrue(fixture.names(chapter, root).none { it.endsWith(".png") })
        assertEquals(3, fixture.served(chapter, root)?.size)
        assertTrue(fixture.leftovers(root).isEmpty())
    }
}
