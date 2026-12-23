package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.OutputRewriteDecision
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.ports.OutputEntryTransformation
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.infrastructure.storage.RewriteFixture.Companion.toJpeg
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

@WithPersistence
class ChapterOutputRewriterTest {
    @TempDir lateinit var directory: Path
    private val fixture by lazy { RewriteFixture(directory) }

    private fun sha256(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test
    fun `folder and CBZ outputs are rebuilt with the replaced images and keep everything else of their manifest`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("converted-$cbz", cbz)
            val before = fixture.manifest(chapter)
            val comicInfo = fixture.bytes(chapter, ComicInfoWriter.NAME)
            val size = ChapterOutputFiles(fixture.downloads).size(fixture.output(chapter))

            val result = fixture.rewriter().rewrite(chapter, toJpeg()) { false }

            assertTrue(result.changed)
            assertEquals(3, result.replacedFiles)
            assertEquals(size, result.previousBytes)
            assertEquals(ChapterOutputFiles(fixture.downloads).size(fixture.output(chapter)), result.bytes)
            // A folder stays a folder and a CBZ a CBZ, at the same place, for the same downloaded chapter.
            assertEquals(chapter, fixture.repository.downloaded(chapter.id))
            assertEquals(cbz, Files.isRegularFile(fixture.output(chapter)))
            val after = fixture.manifest(chapter)
            assertEquals(before.keys.toList(), after.keys.toList())
            for (key in before.keys - "files") assertEquals(before[key], after[key], key)
            val names = mutableListOf<String>()
            for ((old, new) in (before["files"] as JsonArray).zip(after["files"] as JsonArray)) {
                old as JsonObject
                new as JsonObject
                assertEquals(old.keys.toList(), new.keys.toList())
                assertEquals(old["page"], new["page"])
                assertEquals(old["part"], new["part"])
                val name = scalar(new["name"])
                assertEquals(scalar(old["name"]).substringBeforeLast('.') + ".jpg", name)
                val bytes = fixture.bytes(chapter, name)
                assertEquals(bytes.size.toLong(), new["bytes"].longValue())
                assertEquals(sha256(bytes), scalar(new["checksum"]))
                names += name
            }
            assertArrayEquals(comicInfo, fixture.bytes(chapter, ComicInfoWriter.NAME))
            if (cbz) {
                assertEquals(names + ComicInfoWriter.NAME + "manifest.json", fixture.names(chapter))
            } else {
                assertEquals((names + ComicInfoWriter.NAME + "manifest.json").sorted(), fixture.names(chapter))
            }
            // The swapped output passes the validation of promotion and is served whole.
            ChapterOutputFiles(
                fixture.downloads,
            ).validate(fixture.output(chapter), ExpectedOutput(chapter.id, ManifestIdentity.of(chapter), cbz))
            val served = checkNotNull(fixture.served(chapter))
            assertEquals(listOf(0, 1, 2), served.map { it.sourcePage })
            assertTrue(served.all { it.contentType == "image/jpeg" })
            assertTrue(fixture.leftovers().isEmpty())
        }
    }

    @Test
    fun `only the replaced images change and an output whose images are all kept is not rewritten`() {
        for (cbz in listOf(false, true)) {
            val mixed = fixture.download("mixed-$cbz", cbz)
            val only =
                OutputEntryTransformation { entry, input, scratch, cancelled ->
                    if (entry.index == 1) toJpeg().transform(entry, input, scratch, cancelled) else OutputRewriteDecision.Keep
                }
            val original = fixture.names(mixed)
            // The second image (index 1) is replaced; its name keeps the page and part and takes the new extension.
            val second = original[1]
            val untouched = original.filter { it.endsWith(".png") && it != second }.associateWith { fixture.bytes(mixed, it) }
            val result = fixture.rewriter().rewrite(mixed, only) { false }
            assertEquals(1, result.replacedFiles)
            assertEquals(original.map { if (it == second) it.replace(".png", ".jpg") else it }, fixture.names(mixed))
            untouched.forEach { (name, bytes) -> assertArrayEquals(bytes, fixture.bytes(mixed, name), name) }
            assertNotNull(fixture.served(mixed))

            val kept = fixture.download("kept-$cbz", cbz)
            val snapshot = fixture.snapshot(kept)
            val modified = Files.getLastModifiedTime(fixture.output(kept))
            val unchanged = fixture.rewriter().rewrite(kept, { _, _, _, _ -> OutputRewriteDecision.Keep }) { false }
            assertFalse(unchanged.changed)
            assertEquals(0, unchanged.replacedFiles)
            assertEquals(unchanged.previousBytes, unchanged.bytes)
            assertEquals(snapshot, fixture.snapshot(kept))
            assertEquals(modified, Files.getLastModifiedTime(fixture.output(kept)))
            assertTrue(fixture.leftovers().isEmpty())
        }
    }

    @Test
    fun `a failure, a cancellation or an invalid replacement leaves the original intact and no work folder`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("failing-$cbz", cbz)
            val snapshot = fixture.snapshot(chapter)

            fun refused(
                transformation: OutputEntryTransformation,
                rewriter: ChapterOutputRewriter = fixture.rewriter(),
                cancelled: () -> Boolean = { false },
            ): Throwable {
                val failure = assertThrows(RuntimeException::class.java) { rewriter.rewrite(chapter, transformation, cancelled) }
                assertEquals(snapshot, fixture.snapshot(chapter), "original kept ($cbz)")
                assertTrue(fixture.leftovers().isEmpty(), "work folder removed ($cbz)")
                assertNotNull(fixture.served(chapter))
                return failure
            }

            val engine = refused(toJpeg { if (it.index == 1) throw ImageEngineFailure(ImageEngineFailure.FAILED) })
            assertEquals(ImageEngineFailure.FAILED, (engine as ImageEngineFailure).code)

            var transformed = 0
            val counting = toJpeg { transformed++ }
            assertEquals("CANCELLED", (refused(counting) { transformed >= 1 } as FileFailure).code)
            assertEquals(1, transformed)
            // Cancelled once the guard is taken: the new output is complete and valid but never swapped in.
            var late = false
            val guarded = fixture.rewriter(reached = { if (it == RewriteStep.GUARDED) late = true })
            assertEquals("CANCELLED", (refused(toJpeg(), guarded) { late } as FileFailure).code)
            assertTrue(late)

            val wrongFormat =
                OutputEntryTransformation { entry, input, scratch, _ ->
                    OutputRewriteDecision.Replace(Files.copy(input, scratch.resolve("${entry.stem}.jpg")), ImageFormat.JPEG)
                }
            assertEquals(ChapterOutputRewrite.INVALID_REPLACEMENT, (refused(wrongFormat) as FileFailure).code)
            val elsewhere =
                OutputEntryTransformation { entry, _, _, _ ->
                    val outside = Files.write(directory.resolve("outside-${entry.stem}.jpg"), TestImages.jpegHeader(20, 20))
                    OutputRewriteDecision.Replace(outside, ImageFormat.JPEG)
                }
            assertEquals(ChapterOutputRewrite.INVALID_REPLACEMENT, (refused(elsewhere) as FileFailure).code)
            val missing =
                OutputEntryTransformation {
                    _,
                    _,
                    scratch,
                    _,
                    ->
                    OutputRewriteDecision.Replace(scratch.resolve("none.jpg"), ImageFormat.JPEG)
                }
            assertEquals(ChapterOutputRewrite.INVALID_REPLACEMENT, (refused(missing) as FileFailure).code)
        }
    }

    @Test
    fun `an output that fails its own manifest is never rewritten`() {
        val chapter = fixture.download("tampered", cbz = false)
        val image = fixture.output(chapter).resolve(fixture.names(chapter).first())
        Files.write(image, TestImages.png(20, 99))
        val snapshot = fixture.snapshot(chapter)
        var called = false
        val failure =
            assertThrows(FileFailure::class.java) {
                fixture.rewriter().rewrite(chapter, toJpeg { called = true }) { false }
            }
        assertEquals("INVALID_OUTPUT_FILE", failure.code)
        assertFalse(called)
        assertEquals(snapshot, fixture.snapshot(chapter))
        assertTrue(fixture.leftovers().isEmpty())
    }

    @Test
    fun `retitling changes only the series of the metadata, in a folder and in a CBZ`() {
        for (cbz in listOf(false, true)) {
            val chapter = fixture.download("retitled-$cbz", cbz)
            val before = fixture.manifest(chapter)
            val names = fixture.names(chapter)
            val images = names.filter { it.endsWith(".png") }.associateWith { fixture.bytes(chapter, it) }
            val comicInfo = fixture.bytes(chapter, ComicInfoWriter.NAME).toString(Charsets.UTF_8)
            assertTrue("<Series>Title</Series>" in comicInfo)
            val served = fixture.served(chapter)

            val result = fixture.rewriter().retitle(chapter, "Só & <Nível>") { false }

            assertTrue(result.changed)
            assertEquals(ChapterOutputFiles(fixture.downloads).size(fixture.output(chapter)), result.bytes)
            assertEquals(
                comicInfo.replace("<Series>Title</Series>", "<Series>Só &amp; &lt;Nível&gt;</Series>"),
                fixture.bytes(chapter, ComicInfoWriter.NAME).toString(Charsets.UTF_8),
            )
            assertEquals(names, fixture.names(chapter))
            images.forEach { (name, bytes) -> assertArrayEquals(bytes, fixture.bytes(chapter, name), name) }
            val after = fixture.manifest(chapter)
            for (key in before.keys - "metadata") assertEquals(before[key], after[key], key)
            ChapterOutputFiles(fixture.downloads)
                .validate(fixture.output(chapter), ExpectedOutput(chapter.id, ManifestIdentity.of(chapter), cbz))
            assertEquals(served, fixture.served(chapter))
            // The same name again rewrites nothing.
            assertFalse(fixture.rewriter().retitle(chapter, "Só & <Nível>") { false }.changed)
            assertTrue(fixture.leftovers().isEmpty())
        }
    }

    @Test
    fun `an output without metadata gets none from a retitle`() {
        val outputs = DownloadedOutputs(fixture.downloads)
        for (cbz in listOf(false, true)) {
            val chapter = DownloadedOutputs.chapter("plain-$cbz", outputs.write("plain-$cbz", cbz = cbz))
            fixture.repository.register(chapter)
            val snapshot = fixture.snapshot(chapter)
            assertFalse(fixture.rewriter().retitle(chapter, "New") { false }.changed)
            assertEquals(snapshot, fixture.snapshot(chapter))
        }
    }

    @Test
    fun `a stop in the middle of a retitle leaves a whole output after the recovery`() {
        val chapter = fixture.download("stopped", cbz = false)
        for (step in listOf(RewriteStep.MARKER_WRITTEN, RewriteStep.ORIGINAL_MOVED, RewriteStep.REPLACED)) {
            val stopped = directory.resolve("stopped-$step")
            fixture.rewriter(reached = { if (it == step) fixture.stop(stopped) }).retitle(chapter, "At $step") { false }
            fixture.rewriter(root = stopped).recover()
            assertNotNull(fixture.served(chapter, stopped), "$step")
            assertTrue(fixture.leftovers(stopped).isEmpty(), "$step")
        }
    }
}
