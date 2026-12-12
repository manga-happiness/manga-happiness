package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ArchiveImage
import app.mangahappiness.application.models.OutputRewriteDecision
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.ports.OutputEntryTransformation
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.json.JsonValues
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * The CBZ archives the shared writer produces are byte for byte the archives the code wrote before
 * [ChapterArchiveWriter] existed: each one is compared with a reference rebuilt here with that same
 * algorithm (a plain `ZipOutputStream` at level 0, every entry with `time = 0`, the same names and
 * bytes in the same order, written the way each caller wrote them), on the running platform, so the
 * comparison does not depend on the zlib build. The entries themselves are checked against the
 * known inputs of the fixture (fixed ids, header-only JPEG and WebP images).
 */
class ChapterArchiveWriterTest {
    @TempDir lateinit var directory: Path

    private val downloads by lazy { directory.resolve("downloads") }
    private val staging by lazy { LocalDownloadFiles(downloads.resolve("staging")) }

    @Test
    fun `a promoted CBZ has the bytes of the archive written before the writer was extracted`() {
        val archive = downloads.resolve(promote())
        val entries = entries(archive)
        val manifest = JsonValues.parse(entries.last().second.toString(Charsets.UTF_8))
        val images = ChapterOutputFiles(downloads).entries(manifest).map { it.name }
        assertEquals(ComicInfoEntry.expectedNames(images, ComicInfoEntry.declared(manifest)), entries.map { it.first })
        // The tall first page is cut in parts; the short pages are copied as they were staged.
        val bytes = entries.toMap()
        assertTrue(images.count { it.startsWith("000001__") } > 1)
        assertArrayEquals(PAGES[1], bytes.getValue("000002__000001.jpg"))
        assertArrayEquals(PAGES[2], bytes.getValue("000003__000001.jpg"))
        // The processor copied every entry from its file in the work folder.
        assertArrayEquals(reference(entries, manifestAtOnce = false), Files.readAllBytes(archive))
    }

    @Test
    fun `an image rewrite of a CBZ has the bytes of the archive written before the writer was extracted`() {
        val chapter = chapter(promote())
        val archive = downloads.resolve(chapter.relativePath)
        val before = entries(archive)
        // The first image becomes a header-only WebP of the same size; the others are kept.
        val toWebp =
            OutputEntryTransformation { entry, input, scratch, _ ->
                if (entry.index != 0) {
                    OutputRewriteDecision.Keep
                } else {
                    val (width, height) = checkNotNull(Files.newInputStream(input).use { ImageHeaders.dimensions(it) })
                    val target = scratch.resolve("${entry.stem}.webp")
                    Files.write(target, TestImages.webpHeader(width, height))
                    OutputRewriteDecision.Replace(target, ImageFormat.WEBP)
                }
            }
        val result = rewriter(chapter).rewrite(chapter, toWebp) { false }
        assertEquals(1, result.replacedFiles)
        val after = entries(archive)
        val (width, height) = checkNotNull(ImageHeaders.dimensions(ByteArrayInputStream(before.first().second)))
        assertEquals("000001__000001.webp", after.first().first)
        assertArrayEquals(TestImages.webpHeader(width, height), after.first().second)
        assertEquals(before.drop(1).dropLast(1).map { it.first }, after.drop(1).dropLast(1).map { it.first })
        before.drop(1).dropLast(1).zip(after.drop(1).dropLast(1)).forEach { (old, new) ->
            assertArrayEquals(old.second, new.second, old.first)
        }
        assertArrayEquals(reference(after, manifestAtOnce = true), Files.readAllBytes(archive))
    }

    @Test
    fun `a delivered chapter streams the same images and metadata without the manifest`() {
        val chapter = chapter(promote())
        val stored = entries(downloads.resolve(chapter.relativePath))
        val reader = LocalChapterOutputReader(downloads)
        // The stored CBZ goes as it is.
        val archive = checkNotNull(reader.stored(chapter))
        assertArrayEquals(Files.readAllBytes(downloads.resolve(chapter.relativePath)), archive.open(0).use { it.readAllBytes() })
        assertArrayEquals(
            Files.readAllBytes(downloads.resolve(chapter.relativePath)).copyOfRange(5, 15),
            archive.open(5).use { it.readNBytes(10) },
        )

        // A streamed copy keeps the images, in order, and the ComicInfo.xml, and leaves the output open.
        val images = checkNotNull(reader.images(chapter))
        val output = java.io.ByteArrayOutputStream()
        reader.write(
            chapter,
            output,
            { false },
            images.indices.asSequence().map { index ->
                ArchiveImage("%06d__000001.jpg".format(index + 1)) { checkNotNull(reader.open(chapter, index)).input }
            },
        )
        output.write(1)
        val streamed = entries(output.toByteArray().copyOf(output.size() - 1))
        val pages = stored.filter { it.first.matches(ChapterOutputFiles.FILE_NAME) }
        assertEquals(pages.size, streamed.count { it.first.matches(ChapterOutputFiles.FILE_NAME) })
        pages.zip(streamed).forEach { (expected, actual) -> assertArrayEquals(expected.second, actual.second, expected.first) }
        assertTrue(streamed.none { it.first == ChapterOutputFiles.MANIFEST })
        val metadata = stored.firstOrNull { it.first == ComicInfoWriter.NAME }
        if (metadata != null) assertArrayEquals(metadata.second, streamed.last().second)

        // A cancelled delivery stops with a typed failure.
        val cancelled =
            assertThrows(FileFailure::class.java) {
                val first = ArchiveImage("000001__000001.jpg") { checkNotNull(reader.open(chapter, 0)).input }
                reader.write(chapter, java.io.ByteArrayOutputStream(), { true }, sequenceOf(first))
            }
        assertEquals("CANCELLED", cancelled.code)
    }

    @Test
    fun `a promotion cancelled while the archive is written leaves no archive`() {
        val written = mutableListOf<String>()
        val failure =
            assertThrows(FileFailure::class.java) {
                promote(cancelled = { written.size >= 2 }) { written += it }
            }
        assertEquals("CANCELLED", failure.code)
        assertEquals(2, written.size)
        Files.walk(downloads.resolve("library")).use { paths ->
            assertEquals(emptyList<Path>(), paths.filter { Files.isRegularFile(it) }.toList())
        }
    }

    @Test
    fun `entries out of the order of the expected names are refused`() {
        val writer = ChapterArchiveWriter(ChapterOutputFiles(downloads))
        val declared = ComicInfoEntry.of("<ComicInfo/>".toByteArray())
        val image = "000001__000001.jpg"
        val refused: List<Pair<ComicInfoEntry?, ChapterArchiveWriter.Entries.() -> Unit>> =
            listOf(
                // The manifest first, or without the declared ComicInfo.xml.
                null to { write(ChapterOutputFiles.MANIFEST, byteArrayOf()) },
                declared to {
                    write(image, byteArrayOf())
                    write(ChapterOutputFiles.MANIFEST, byteArrayOf())
                },
                // A ComicInfo.xml the manifest does not declare, or an image after it.
                null to {
                    write(image, byteArrayOf())
                    write(ComicInfoWriter.NAME, byteArrayOf())
                },
                declared to {
                    write(image, byteArrayOf())
                    write(ComicInfoWriter.NAME, byteArrayOf())
                    write("000002__000001.jpg", byteArrayOf())
                },
                // An unknown name, anything after the manifest, and an archive without it.
                null to { write("other.txt", byteArrayOf()) },
                null to {
                    write(image, byteArrayOf())
                    write(ChapterOutputFiles.MANIFEST, byteArrayOf())
                    write("000002__000001.jpg", byteArrayOf())
                },
                null to { write(image, byteArrayOf()) },
            )
        for ((index, case) in refused.withIndex()) {
            val (metadata, entries) = case
            val target = directory.resolve("refused-$index.cbz")
            val failure = assertThrows(FileFailure::class.java) { writer.write(target, metadata, { false }, entries) }
            assertEquals("INVALID_OUTPUT_ORDER", failure.code, "case $index")
        }
        val target = directory.resolve("accepted.cbz")
        writer.write(target, declared, { false }) {
            write(image, byteArrayOf(1))
            write(ComicInfoWriter.NAME, byteArrayOf(2))
            write(ChapterOutputFiles.MANIFEST, byteArrayOf(3))
        }
        ZipFile(target.toFile()).use { zip ->
            assertEquals(
                ComicInfoEntry.expectedNames(listOf(image), declared),
                zip
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .toList(),
            )
        }
    }

    /** Promotes the fixed chapter as a CBZ (a tall first page cut in parts, two short ones) and returns its relative path. */
    private fun promote(
        cancelled: () -> Boolean = { false },
        archiveEntry: (String) -> Unit = {},
    ): String {
        val pages =
            PAGES.mapIndexed {
                index,
                bytes,
                ->
                val page =
                    DownloadPage(JOB.id, "page-$index", index, SourceReference("source", "page-$index", "{}"), operationId = "op-$index")
                val stored = staging.receive(page, SourceImage("image/jpeg", bytes.size.toLong(), ByteArrayInputStream(bytes))) { false }
                page.copy(
                    status = PageStatus.COMPLETE,
                    fileName = stored.fileName,
                    bytes = stored.bytes,
                    contentType = stored.contentType,
                    checksum = stored.checksum,
                )
            }
        return LocalChapterProcessor(
            downloads,
            staging,
            testTransformer(),
            testWriter(),
            archiveEntry = archiveEntry,
        ).process(JOB, pages, cancelled = cancelled).path
    }

    /** The downloaded chapter of the promoted output, with a chapter key its manifest lacks. */
    private fun chapter(relativePath: String) =
        DownloadedChapter(
            JOB.id,
            "library-work",
            "chapter-key",
            JOB.sourceId,
            JOB.mangaId,
            JOB.chapterId,
            JOB.chapterNumber,
            JOB.mangaTitle,
            JOB.chapterName,
            relativePath,
            OutputFormat.CBZ,
            4,
            Files.size(downloads.resolve(relativePath)),
            DownloadOrigin.DOWNLOADED,
            0,
        )

    private fun rewriter(chapter: DownloadedChapter) =
        ChapterOutputRewriter(downloads, MemoryDownloadedChapterGuard(), { id -> chapter.takeIf { it.id == id } })

    /** The entries of the archive [path], in order, with their bytes. */
    private fun entries(bytes: ByteArray): List<Pair<String, ByteArray>> =
        java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
            generateSequence { input.nextEntry }.map { it.name to input.readAllBytes() }.toList()
        }

    private fun entries(path: Path): List<Pair<String, ByteArray>> =
        ZipFile(path.toFile()).use { zip ->
            zip
                .entries()
                .asSequence()
                .map { entry -> entry.name to zip.getInputStream(entry).use { it.readAllBytes() } }
                .toList()
        }

    /**
     * [entries] archived by the algorithm the processor and the rewriter used before the shared writer:
     * a `ZipOutputStream` buffered by 64 KiB, level 0, each entry with `time = 0`, its content copied in
     * 64 KiB buffers, except the manifest, written at once when [manifestAtOnce] (the rewriter).
     */
    private fun reference(
        entries: List<Pair<String, ByteArray>>,
        manifestAtOnce: Boolean,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output.buffered(64 * 1024)).use { zip ->
            zip.setLevel(0)
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name).also { it.time = 0 })
                if (manifestAtOnce && name == ChapterOutputFiles.MANIFEST) {
                    zip.write(bytes)
                } else {
                    val input = ByteArrayInputStream(bytes)
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val length = input.read(buffer)
                        if (length < 0) break
                        zip.write(buffer, 0, length)
                    }
                }
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private companion object {
        val JOB =
            DownloadJob(
                id = "reference-archive-0001",
                sourceId = "source",
                mangaId = "manga",
                chapterId = "chapter-1",
                mangaTitle = "Pinned Title",
                chapterName = "Chapter 1",
                chapterReference = SourceReference("source", "chapter-1", "{}"),
                options = OutputOptions(saveAsCbz = true, splitTallImages = true, splitTargetHeightPx = 50),
                createdAt = 0,
                updatedAt = 0,
                chapterNumber = "1",
            )

        /** The staged pages: a tall one the fake engine cuts in parts, then two short ones kept whole. */
        val PAGES = listOf(TestImages.jpegHeader(20, 120), TestImages.jpegHeader(20, 30), TestImages.jpegHeader(24, 40))
    }
}
