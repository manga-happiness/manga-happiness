package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ChapterVerification
import app.mangahappiness.application.models.ChapterVerificationStatus
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.json.JsonValues
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalChapterOutputReaderTest {
    @TempDir lateinit var directory: Path
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")) }

    private fun encoded(
        format: String,
        width: Int,
        height: Int,
    ): ByteArray =
        when (format) {
            "jpg" -> TestImages.jpegHeader(width, height)
            "gif" -> TestImages.gifHeader(width, height)
            else -> TestImages.png(width, height)
        }

    /** A minimal AVIF header: `ftyp` followed by an `ispe` property of 33×50. */
    private fun avif(): ByteArray =
        byteArrayOf(0, 0, 0, 24) + "ftypavif".toByteArray() + byteArrayOf(0, 0, 0, 0) + "avifmif1".toByteArray() +
            byteArrayOf(0, 0, 0, 20) + "ispe".toByteArray() + byteArrayOf(0, 0, 0, 0, 0, 0, 0, 33, 0, 0, 0, 50)

    private fun sha256(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** The downloaded chapter [id] of `source`/`manga`/`chapter`, recording [output] relative to the download folder. */
    private fun job(
        id: String,
        output: Path?,
        cbz: Boolean,
    ) = DownloadedOutputs.chapter(
        id,
        output?.let { downloads.relativize(it).joinToString("/") } ?: "library/manga-title-12345678/chapter-chapter-$id",
        "chapter",
        cbz = cbz,
    )

    /** Writes an output exactly where and how `LocalChapterProcessor` promotes it: (page, part, name, bytes). */
    private fun output(
        jobId: String,
        cbz: Boolean,
        files: List<Triple<Int, Int, Pair<String, ByteArray>>>,
        chapter: Map<String, String?>? = null,
        downloadId: String? = jobId,
        comicInfo: ByteArray? = null,
        metadata: List<Map<String, Any>>? = null,
    ): Path {
        val folder = Files.createDirectories(downloads.resolve("library/manga-title-12345678")).resolve("chapter-chapter-$jobId")
        val manifest =
            JsonValues
                .encode(
                    listOfNotNull(
                        "version" to 1,
                        downloadId?.let { "downloadId" to it },
                        chapter?.let { "chapter" to it },
                        "sourcePageCount" to files.map { it.first }.distinct().size,
                        "outputFileCount" to files.size,
                        "options" to mapOf("saveAsCbz" to cbz, "splitTallImages" to true, "splitTargetHeightPx" to 4096),
                        "sourceChecksums" to emptyList<String>(),
                        "files" to
                            files.map { (page, part, file) ->
                                mapOf(
                                    "page" to page,
                                    "part" to part,
                                    "name" to file.first,
                                    "bytes" to file.second.size,
                                    "checksum" to sha256(file.second),
                                )
                            },
                        "warnings" to emptyList<String>(),
                        metadata?.let { "metadata" to it },
                    ).toMap(),
                ).toByteArray()
        if (!cbz) {
            Files.createDirectories(folder)
            files.forEach { (_, _, file) -> Files.write(folder.resolve(file.first), file.second) }
            comicInfo?.let { Files.write(folder.resolve("ComicInfo.xml"), it) }
            Files.write(folder.resolve("manifest.json"), manifest)
            return folder
        }
        val archive = folder.resolveSibling("${folder.fileName}.cbz")
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            zip.setLevel(0)
            val extras = listOfNotNull(comicInfo?.let { "ComicInfo.xml" to it }, "manifest.json" to manifest)
            for ((name, bytes) in files.map { it.third } + extras) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return archive
    }

    private val formats by lazy {
        listOf(
            Triple(0, 0, "000000__000000.jpg" to encoded("jpg", 30, 40)),
            Triple(1, 0, "000001__000000.png" to encoded("png", 50, 20)),
            Triple(2, 0, "000002__000000.gif" to encoded("gif", 11, 22)),
            Triple(3, 0, "000003__000000.webp" to Files.readAllBytes(Path.of(javaClass.getResource("/images/static.webp")!!.toURI()))),
            Triple(4, 0, "000004__000000.avif" to avif()),
        )
    }

    @Test
    fun `folder and CBZ outputs list every format with its size and serve verified bytes`() {
        val reader = LocalChapterOutputReader(downloads)
        for (cbz in listOf(false, true)) {
            val id = if (cbz) "job-cbz" else "job-folder"
            val job = job(id, output(id, cbz, formats), cbz)
            val images = checkNotNull(reader.images(job))
            assertEquals(listOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif"), images.map { it.contentType })
            assertEquals(listOf(30 to 40, 50 to 20, 11 to 22, 10 to 60, 33 to 50), images.map { it.width to it.height })
            assertEquals(listOf(0, 1, 2, 3, 4), images.map { it.sourcePage })
            assertEquals(List(5) { 1 }, images.map { it.part })
            formats.forEachIndexed { index, (_, _, file) ->
                val content = checkNotNull(reader.open(job, index))
                content.use {
                    assertEquals(sha256(file.second), it.checksum)
                    assertEquals(file.second.size.toLong(), it.contentLength)
                    assertArrayEquals(file.second, it.input.readAllBytes())
                }
            }
            assertNull(reader.open(job, 5))
        }
    }

    @Test
    fun `split parts of a page are consecutive images numbered from one`() {
        val png = encoded("png", 20, 40)
        val files = (0..2).map { Triple(0, it, "000000__00000$it.png" to png) } + Triple(1, 0, "000001__000000.png" to png)
        val job = job("job-split", output("job-split", true, files), true)
        val images = checkNotNull(LocalChapterOutputReader(downloads).images(job))
        assertEquals(listOf(0 to 1, 0 to 2, 0 to 3, 1 to 1), images.map { it.sourcePage to it.part })
    }

    @Test
    fun `a real processor output is read back`() {
        val files = LocalDownloadFiles(downloads.resolve("staging"))
        val job =
            DownloadJob(
                "job-real",
                "source",
                "manga",
                "chapter",
                "Title",
                "Chapter",
                SourceReference("source", "chapter", """{"id":"chapter"}"""),
                OutputOptions(true, true, 50),
                JobStatus.PROCESSING,
                1,
                1,
            )
        val pages =
            (0..1).map { index ->
                val page =
                    DownloadPage(
                        job.id,
                        "p$index",
                        index,
                        SourceReference("source", "p$index", """{"id":"p$index"}"""),
                        operationId = "image-$index",
                    )
                val bytes = encoded("png", 20, if (index == 0) 120 else 20)
                val stored = files.receive(page, SourceImage("image/png", bytes.size.toLong(), ByteArrayInputStream(bytes))) { false }
                page.copy(
                    status = PageStatus.COMPLETE,
                    fileName = stored.fileName,
                    bytes = stored.bytes,
                    contentType = stored.contentType,
                    checksum = stored.checksum,
                )
            }
        val output = LocalChapterProcessor(downloads, files, testTransformer(), testWriter()).process(job, pages) { false }
        val completed = DownloadedOutputs.chapter(job.id, output.path, "chapter")
        val images = checkNotNull(LocalChapterOutputReader(downloads).images(completed))
        assertEquals(output.outputFileCount, images.size)
        assertEquals(listOf(0, 0, 0, 1), images.map { it.sourcePage })
        assertEquals(listOf(1, 2, 3, 1), images.map { it.part })
        assertEquals(20, images.first().width)
    }

    @Test
    fun `only the declared ComicInfo is accepted, by its size, and it never becomes a page`() {
        val reader = LocalChapterOutputReader(downloads)
        val storage = LocalChapterOutputStore(downloads)
        val xml = "<ComicInfo/>".toByteArray()
        val altered = "<ComicInf0/>".toByteArray()
        val entry = mapOf("name" to "ComicInfo.xml", "bytes" to xml.size, "checksum" to sha256(xml))
        for (cbz in listOf(false, true)) {
            val validId = "valid-$cbz"
            val valid = output(validId, cbz, formats, comicInfo = xml, metadata = listOf(entry))
            val chapter = job(validId, valid, cbz)
            assertEquals(formats.size, reader.images(chapter)?.size)
            assertNull(reader.open(chapter, formats.size))
            if (!cbz) {
                // A folder's signature does not cover ComicInfo.xml: an in-place edit is seen by its size...
                Files.write(valid.resolve("ComicInfo.xml"), altered + altered)
                assertNull(reader.images(chapter))
                assertNull(reader.open(chapter, 0))
                // ...and one that keeps the size only by the explicit check.
                Files.write(valid.resolve("ComicInfo.xml"), altered)
                assertEquals(formats.size, reader.images(chapter)?.size)
                assertEquals(
                    ChapterVerification(ChapterVerificationStatus.MISMATCH, formats.size, emptyList(), true),
                    reader.verify(chapter),
                )
            }
            // Reading compares sizes, never SHA-256: altered content of the declared size is read, the check reports it.
            val alteredId = "altered-$cbz"
            val alteredChapter = job(alteredId, output(alteredId, cbz, formats, comicInfo = altered, metadata = listOf(entry)), cbz)
            assertEquals(formats.size, reader.images(alteredChapter)?.size)
            assertEquals(ChapterVerificationStatus.MISMATCH, reader.verify(alteredChapter).status)
            assertTrue(reader.verify(alteredChapter).metadataMismatch)
            assertThrows(FileFailure::class.java) { storage.removeOutput(alteredChapter.relativePath, alteredId) }
            val invalid =
                listOf(
                    Triple("missing", null, listOf(entry)),
                    Triple("undeclared", xml, null),
                    Triple("unknown", xml, listOf(entry + ("name" to "Other.xml"))),
                    Triple("duplicate", xml, listOf(entry, entry)),
                )
            for ((scenario, bytes, metadata) in invalid) {
                val id = "$scenario-$cbz"
                val path = output(id, cbz, formats, comicInfo = bytes, metadata = metadata)
                val invalidChapter = job(id, path, cbz)
                assertNull(reader.images(invalidChapter), id)
                assertNull(reader.open(invalidChapter, 0), id)
                assertEquals(ChapterVerificationStatus.UNREADABLE, reader.verify(invalidChapter).status, id)
                assertThrows(FileFailure::class.java) { storage.removeOutput(invalidChapter.relativePath, id) }
            }
        }
    }

    @Test
    fun `reading never hashes a page and only the explicit check compares every SHA-256`() {
        val reader = LocalChapterOutputReader(downloads)
        for (cbz in listOf(false, true)) {
            val id = "checked-$cbz"
            val path = output(id, cbz, formats)
            val chapter = job(id, path, cbz)
            assertEquals(ChapterVerification(ChapterVerificationStatus.VERIFIED, formats.size), reader.verify(chapter))
            // One byte of the second page changes and its size stays.
            val original = formats[1].third.second
            if (cbz) {
                val bytes = Files.readAllBytes(path)
                val at = (0..bytes.size - original.size).single { start -> original.indices.all { bytes[start + it] == original[it] } }
                bytes[at + original.size - 1] = (bytes[at + original.size - 1] + 1).toByte()
                Files.write(path, bytes)
            } else {
                val page = path.resolve(formats[1].third.first)
                Files.write(page, original.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
            }
            assertEquals(formats.size, reader.images(chapter)?.size)
            val served = checkNotNull(reader.open(chapter, 1)).use { it.input.readAllBytes() }
            assertEquals(original.size, served.size)
            assertFalse(original.contentEquals(served))
            assertEquals(ChapterVerification(ChapterVerificationStatus.MISMATCH, formats.size, listOf(2)), reader.verify(chapter))
            // A page whose size changed is not served, and the output is not read until it matches again.
            if (!cbz) {
                Files.write(path.resolve(formats[1].third.first), original + byteArrayOf(0))
                assertNull(reader.open(chapter, 1))
                assertNull(reader.images(chapter))
                assertEquals(ChapterVerificationStatus.UNREADABLE, reader.verify(chapter).status)
            }
        }
        val missing = job("missing-output", null, true)
        assertEquals(ChapterVerification(ChapterVerificationStatus.UNREADABLE), reader.verify(missing))
    }

    @Test
    fun `removed, unfinished, tampered and foreign outputs are never read`() {
        val reader = LocalChapterOutputReader(downloads)
        val path = output("job-a", false, formats)
        val valid = job("job-a", path, false)
        assertNotNull(reader.images(valid))
        assertNull(reader.images(valid.copy(format = OutputFormat.CBZ)))
        // Another downloaded chapter's output, or a folder whose manifest names another one.
        assertNull(reader.images(job("job-b", path, false)))
        val foreign = output("job-c", false, formats, downloadId = "job-other")
        assertNull(reader.images(job("job-c", foreign, false)))
        // Paths outside the processor's layout.
        val outside = Files.createDirectories(downloads.resolve("elsewhere/chapter-chapter-job-a"))
        assertNull(reader.images(valid.copy(relativePath = downloads.relativize(outside).joinToString("/"))))
        assertNull(reader.images(valid.copy(relativePath = "../chapter-chapter-job-a")))
        assertNull(reader.images(valid.copy(relativePath = "library/../library/manga-title-12345678/chapter-chapter-job-a")))
        assertNull(reader.images(valid.copy(relativePath = path.toString())))
        // A changed file makes the output invalid, also after it was listed once.
        val tampered = output("job-t", false, formats)
        val job = job("job-t", tampered, false)
        assertNotNull(reader.images(job))
        Files.write(tampered.resolve("000001__000000.png"), encoded("png", 50, 21))
        assertNull(reader.open(job, 1))
        assertNull(reader.images(job))
        // An extra file the manifest does not list.
        val extra = output("job-x", false, formats)
        Files.writeString(extra.resolve("notes.txt"), "x")
        assertNull(reader.images(job("job-x", extra, false)))
        // A tampered manifest.
        val manifest = output("job-m", true, formats)
        val bytes = Files.readAllBytes(manifest)
        Files.write(manifest, bytes.copyOf(bytes.size - 30))
        assertNull(reader.images(job("job-m", manifest, true)))
    }

    @Test
    fun `the chapter identity in the manifest must name the job's chapter`() {
        val reader = LocalChapterOutputReader(downloads)
        val identity = mapOf("sourceId" to "source", "mangaId" to "manga", "chapterId" to "chapter", "number" to "12")
        for (cbz in listOf(false, true)) {
            val suffix = if (cbz) "cbz" else "folder"
            // A manifest written before the identity existed is still read.
            assertNotNull(reader.images(job("old-$suffix", output("old-$suffix", cbz, formats), cbz)))
            val same = job("same-$suffix", output("same-$suffix", cbz, formats, chapter = identity), cbz).copy(chapterNumber = "12")
            assertNotNull(reader.images(same))
            // Another chapter or a malformed identity is a conflict, never served.
            val other = output("other-$suffix", cbz, formats, chapter = identity + ("chapterId" to "another"))
            assertNull(reader.images(job("other-$suffix", other, cbz).copy(chapterNumber = "12")))
            // The source may correct the number, and a migration changes the key, after the download.
            val number = output("number-$suffix", cbz, formats, chapter = identity)
            assertNotNull(reader.images(job("number-$suffix", number, cbz).copy(chapterNumber = "13")))
            val malformed = output("malformed-$suffix", cbz, formats, chapter = identity + ("sourceId" to ""))
            assertNull(reader.images(job("malformed-$suffix", malformed, cbz).copy(chapterNumber = "12")))
        }
    }

    @Test
    fun `a manifest names its downloaded chapter by downloadId`() {
        val reader = LocalChapterOutputReader(downloads)
        for (cbz in listOf(false, true)) {
            val suffix = if (cbz) "cbz" else "folder"
            val named = output("named-$suffix", cbz, formats)
            assertNotNull(reader.images(job("named-$suffix", named, cbz)))
            // A manifest without downloadId, or one naming another download, is never served.
            val unnamed = output("unnamed-$suffix", cbz, formats, downloadId = null)
            assertNull(reader.images(job("unnamed-$suffix", unnamed, cbz)))
            val other = output("other-$suffix", cbz, formats, downloadId = "someone-else")
            assertNull(reader.images(job("other-$suffix", other, cbz)))
        }
    }

    @Test
    fun `outputs reached through a link or junction are refused`() {
        val external = Files.createDirectories(directory.resolve("external"))
        val target = output("job-l", false, formats)
        val moved = Files.move(target.parent, external.resolve("manga-title-12345678"))
        val link = downloads.resolve("library/manga-title-12345678")
        if (System.getProperty("os.name").startsWith("Windows")) {
            val process = ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), moved.toString()).redirectErrorStream(true).start()
            val result = process.inputStream.readAllBytes().toString(Charsets.UTF_8)
            check(process.waitFor() == 0) { result }
        } else {
            Files.createSymbolicLink(link, moved)
        }
        assertNull(LocalChapterOutputReader(downloads).images(job("job-l", target, false)))
    }
}
