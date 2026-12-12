package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.infrastructure.storage.RewriteFixture.Companion.other
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** The container conversion of [ChapterOutputRewriter]: a folder becomes a CBZ, or a CBZ a folder, and only that changes. */
@WithPersistence
class ChapterContainerConversionTest {
    @TempDir lateinit var directory: Path
    private val fixture by lazy { RewriteFixture(directory) }

    private fun place(relative: String): Path = fixture.downloads.resolve(relative)

    /** The original stays served, whole and unchanged, at the place the unchanged record names; nothing is left elsewhere. */
    private fun untouched(
        chapter: DownloadedChapter,
        original: Map<String, List<Byte>>,
    ) {
        assertEquals(chapter, fixture.repository.downloaded(chapter.id))
        assertEquals(original, fixture.snapshot(chapter))
        assertEquals(3, fixture.served(chapter)?.size)
        assertFalse(Files.exists(place(fixture.counterpart(chapter))))
        assertTrue(fixture.leftovers().isEmpty())
    }

    @Test
    fun `Folder to CBZ and CBZ to folder keep the images, ComicInfo, order and manifest except saveAsCbz`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("container-$cbz", cbz)
            val before = fixture.manifest(chapter)
            val images = (before["files"] as JsonArray).map { scalar((it as JsonObject)["name"]) }
            val contents = (images + ComicInfoWriter.NAME).associateWith { fixture.bytes(chapter, it) }
            val size = ChapterOutputFiles(fixture.downloads).size(fixture.output(chapter))
            val progress = mutableListOf<Pair<Int, Int>>()

            val result = fixture.convert(chapter, progress = { done, total -> progress += done to total })

            // The record moved to the same name with `.cbz` added or removed, in the same work folder.
            val moved = checkNotNull(fixture.repository.downloaded(chapter.id))
            assertEquals(fixture.counterpart(chapter), result.relativePath)
            assertEquals(chapter.copy(relativePath = result.relativePath, format = other(chapter), bytes = result.bytes), moved)
            assertEquals(size, result.previousBytes)
            assertEquals(ChapterOutputFiles(fixture.downloads).size(fixture.output(moved)), result.bytes)
            assertEquals(3, result.files)
            assertTrue(result.oldOutputRemoved)
            assertEquals(!cbz, Files.isRegularFile(fixture.output(moved)))
            assertFalse(Files.exists(fixture.output(chapter)), "the old output is gone")
            // The same images and ComicInfo.xml, byte for byte, in the same order (the archive's entry order).
            for ((name, bytes) in contents) assertArrayEquals(bytes, fixture.bytes(moved, name), name)
            val names = images + ComicInfoWriter.NAME + ChapterOutputFiles.MANIFEST
            assertEquals(if (cbz) names.sorted() else names, fixture.names(moved))
            // The manifest is the original with only options.saveAsCbz changed, fields in their order.
            val after = fixture.manifest(moved)
            assertEquals(before.keys.toList(), after.keys.toList())
            for (key in before.keys - "options") assertEquals(before[key], after[key], key)
            assertEquals(ManifestOptions.withSaveAsCbz(before, !cbz), after)
            assertArrayEquals(
                ChapterOutputFiles.bytes(ManifestOptions.withSaveAsCbz(before, !cbz)),
                fixture.bytes(moved, ChapterOutputFiles.MANIFEST),
            )
            val expected = ExpectedOutput(moved.id, ManifestIdentity.of(moved), !cbz)
            ChapterOutputFiles(fixture.downloads).validate(fixture.output(moved), expected)
            assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progress)
            assertEquals(listOf(0, 1, 2), fixture.served(moved)?.map { it.sourcePage })
            assertTrue(fixture.leftovers().isEmpty())
        }
    }

    @Test
    fun `converting back gives the original output byte for byte`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("round-$cbz", cbz)
            val original = fixture.snapshot(chapter)
            fixture.convert(chapter)
            val back = fixture.convert(checkNotNull(fixture.repository.downloaded(chapter.id)))
            assertEquals(chapter.relativePath, back.relativePath)
            assertEquals(chapter.copy(bytes = back.bytes), fixture.repository.downloaded(chapter.id))
            assertEquals(original, fixture.snapshot(chapter))
            assertTrue(fixture.leftovers().isEmpty())
        }
    }

    @Test
    fun `a chapter already in the target container is refused before anything is read`() {
        val chapter = fixture.download("same", cbz = true)
        assertThrows(IllegalArgumentException::class.java) {
            fixture.rewriter().convertContainer(chapter, OutputFormat.CBZ, { _, _ -> }, { false }) { _, _ -> true }
        }
        assertTrue(fixture.leftovers().isEmpty())
    }

    @Test
    fun `a cancellation before the commit leaves the original served and nothing else`() {
        for (cbz in listOf(false, true)) {
            for (step in listOf("build", "guard")) {
                val chapter = fixture.download("cancel-$cbz-$step", cbz)
                val original = fixture.snapshot(chapter)
                var cancel = false
                val failure =
                    assertThrows(FileFailure::class.java) {
                        fixture.convert(
                            chapter,
                            fixture.rewriter(reached = { if (it == RewriteStep.GUARDED && step == "guard") cancel = true }),
                            progress = { done, _ -> if (done == 1 && step == "build") cancel = true },
                            cancelled = { cancel },
                        )
                    }
                assertEquals("CANCELLED", failure.code, "$cbz $step")
                untouched(chapter, original)
            }
        }
    }

    @Test
    fun `a refused or failed commit takes the new output back and keeps the original served`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("refused-$cbz", cbz)
            val original = fixture.snapshot(chapter)
            var seen: Pair<String, Long>? = null
            val refused =
                assertThrows(FileFailure::class.java) {
                    fixture.convert(chapter, commit = { path, bytes ->
                        // The new output is complete in its place when the commit is asked.
                        assertTrue(Files.exists(place(path)))
                        seen = path to bytes
                        false
                    })
                }
            assertEquals(ChapterOutputRewrite.CHAPTER_CHANGED, refused.code)
            assertEquals(fixture.counterpart(chapter), seen?.first)
            untouched(chapter, original)

            val failed =
                assertThrows(IllegalStateException::class.java) {
                    fixture.convert(chapter, commit = { _, _ -> throw IllegalStateException("database gone") })
                }
            assertEquals("database gone", failed.message)
            untouched(chapter, original)
        }
    }

    @Test
    fun `a commit that took effect before failing keeps the new output and the marker settles the original`() {
        val chapter = fixture.download("late-commit", cbz = false)
        assertThrows(IllegalStateException::class.java) {
            fixture.convert(chapter, commit = { path, bytes ->
                check(fixture.repository.relocated(chapter.id, chapter.relativePath, path, OutputFormat.CBZ, bytes))
                throw IllegalStateException("lost reply")
            })
        }
        // The record names the new output: it is never taken back, and the original waits for the settlement.
        val moved = checkNotNull(fixture.repository.downloaded(chapter.id))
        assertEquals(3, fixture.served(moved)?.size)
        assertTrue(Files.isDirectory(fixture.output(chapter)))
        assertEquals(listOf("rewrite-${chapter.id}"), fixture.leftovers())
        assertEquals(OutputRewriteRecovery(1, 0, 0, emptyMap()), fixture.rewriter().recover())
        assertFalse(Files.exists(fixture.output(chapter)))
        assertEquals(3, fixture.served(moved)?.size)
        assertTrue(fixture.leftovers().isEmpty())
    }

    @Test
    fun `Something already at the target place is never deleted and the original stays`() {
        for (cbz in listOf(false, true)) {
            for (late in listOf(false, true)) {
                val chapter = fixture.download("occupied-$cbz-$late", cbz)
                val original = fixture.snapshot(chapter)
                val target = place(fixture.counterpart(chapter))

                // A folder where the folder would go, a file where the CBZ would go; late, it appears during the build.
                fun occupy() {
                    if (cbz) {
                        Files.createDirectories(target)
                        Files.writeString(target.resolve("note.txt"), "mine")
                    } else {
                        Files.writeString(target, "not an archive")
                    }
                }
                if (!late) occupy()
                val failure =
                    assertThrows(FileFailure::class.java) {
                        fixture.convert(chapter, fixture.rewriter(reached = { if (it == RewriteStep.GUARDED && late) occupy() }))
                    }
                assertEquals(ChapterOutputRewrite.TARGET_OCCUPIED, failure.code)
                assertEquals(chapter, fixture.repository.downloaded(chapter.id))
                assertEquals(original, fixture.snapshot(chapter))
                assertEquals(3, fixture.served(chapter)?.size)
                if (cbz) {
                    assertEquals(listOf("note.txt"), Files.list(target).use { list -> list.toList().map { it.fileName.toString() } })
                    assertEquals("mine", Files.readString(target.resolve("note.txt")))
                } else {
                    assertEquals("not an archive", Files.readString(target))
                }
                assertTrue(fixture.leftovers().isEmpty())
            }
        }
    }

    @Test
    fun `Copy of one image fails and the chapter stays in its container`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("copy-$cbz", cbz)
            val original = fixture.snapshot(chapter)
            val second = scalar(((fixture.manifest(chapter)["files"] as JsonArray)[1] as JsonObject)["name"])
            val rewriter = fixture.rewriter(archiveEntry = { if (it == second) throw IOException("disk full") })
            assertThrows(IOException::class.java) { fixture.convert(chapter, rewriter) }
            untouched(chapter, original)
        }
    }

    @Test
    fun `an output that fails its own manifest is never converted`() {
        val chapter = fixture.download("broken", cbz = false)
        val image = Files.list(fixture.output(chapter)).use { list -> list.toList().first { it.fileName.toString().endsWith(".png") } }
        Files.write(image, Files.readAllBytes(image).also { it[it.size - 1] = (it.last() + 1).toByte() })
        val original = fixture.snapshot(chapter)
        val failure = assertThrows(FileFailure::class.java) { fixture.convert(chapter) }
        assertEquals("INVALID_OUTPUT_FILE", failure.code)
        assertEquals(chapter, fixture.repository.downloaded(chapter.id))
        assertEquals(original, fixture.snapshot(chapter))
        assertFalse(Files.exists(place(fixture.counterpart(chapter))))
        assertTrue(fixture.leftovers().isEmpty())
    }
}
