package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalChapterOutputStoreTest {
    @TempDir lateinit var directory: Path

    private val root by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath(NOFOLLOW_LINKS) }
    private val manga by lazy { Files.createDirectories(root.resolve("library/manga-Title-0123abcd")) }

    /** The path of [output] relative to the download folder, as a downloaded chapter records it. */
    private fun relative(output: Path): String = root.relativize(output).joinToString("/")

    private fun manifest(jobId: String) = """{"version":1,"downloadId":"$jobId"}"""

    private fun folder(
        jobId: String,
        manifestJobId: String? = jobId,
    ): Path {
        val folder = Files.createDirectories(manga.resolve("chapter-Chapter-$jobId"))
        Files.write(folder.resolve("000000__000000.png"), ByteArray(10))
        Files.write(folder.resolve("000001__000000.png"), ByteArray(20))
        manifestJobId?.let { Files.writeString(folder.resolve("manifest.json"), manifest(it)) }
        return folder
    }

    private fun cbz(
        jobId: String,
        manifestJobId: String? = jobId,
    ): Path {
        val file = manga.resolve("chapter-Chapter-$jobId.cbz")
        ZipOutputStream(Files.newOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("000000__000000.png"))
            zip.write(ByteArray(10))
            zip.closeEntry()
            manifestJobId?.let {
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest(it).toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private fun tree(path: Path): Long = Files.walk(path).use { stream -> stream.filter(Files::isRegularFile).mapToLong(Files::size).sum() }

    @Test
    fun `measures only final outputs and removes an owned folder and CBZ`() {
        val store = LocalChapterOutputStore(root)
        assertEquals(0, store.usageBytes())
        val folder = folder("job-folder")
        val archive = cbz("job-cbz")
        Files.createDirectories(root.resolve("staging/job-folder")).also { Files.write(it.resolve("page"), ByteArray(100)) }
        Files.createDirectories(root.resolve("staging/.processing/job-x")).also { Files.write(it.resolve("page"), ByteArray(100)) }
        Files.write(manga.resolve("chapter-Chapter-job-next.cbz.part"), ByteArray(100))
        val folderBytes = tree(folder)
        val archiveBytes = Files.size(archive)
        assertEquals(folderBytes + archiveBytes, store.usageBytes())

        assertEquals(folderBytes, store.removeOutput(relative(folder), "job-folder"))
        assertFalse(Files.exists(folder))
        assertEquals(archiveBytes, store.usageBytes())
        assertEquals(archiveBytes, store.removeOutput(relative(archive), "job-cbz"))
        assertFalse(Files.exists(archive))
        assertTrue(Files.exists(root.resolve("staging/job-folder/page")))
        assertTrue(Files.exists(root.resolve("staging/.processing/job-x/page")))
        assertTrue(Files.exists(manga), "the unfinished part keeps the manga folder")
        assertEquals(0, store.usageBytes())
    }

    @Test
    fun `missing outputs count as removed and empty manga folders are dropped`() {
        val store = LocalChapterOutputStore(root)
        val folder = folder("job-a")
        assertEquals(tree(folder), store.removeOutput(relative(folder), "job-a"))
        assertFalse(Files.exists(manga))
        assertEquals(0, store.removeOutput(relative(folder), "job-a"))
        assertEquals(0, store.removeOutput("library/manga-Title-0123abcd/chapter-Chapter-job-b.cbz", "job-b"))
    }

    @Test
    fun `foreign outputs and files are kept`() {
        val store = LocalChapterOutputStore(root)
        val other = folder("job-a", manifestJobId = "job-other")
        val bare = cbz("job-b", manifestJobId = null)
        val foreign = Files.writeString(manga.resolve("notes.txt"), "user file")
        val outside = Files.writeString(directory.resolve("outside.cbz"), "outside")

        for ((removal, code) in listOf(
            (relative(other) to "job-a") to "OUTPUT_CONFLICT",
            (relative(bare) to "job-b") to "OUTPUT_CONFLICT",
            (relative(other) to "job-other") to "INVALID_STORAGE_PATH",
            (relative(foreign) to "job-c") to "INVALID_STORAGE_PATH",
            ("../outside.cbz" to "job-d") to "INVALID_STORAGE_PATH",
            ("library/manga-Title-0123abcd/../../outside-job-d.cbz" to "job-d") to "INVALID_STORAGE_PATH",
            ("/abs/library/manga-x/chapter-c-job-d" to "job-d") to "INVALID_STORAGE_PATH",
            (relative(other) to "../x") to "INVALID_STORAGE_ID",
        )) {
            assertEquals(code, assertThrows(FileFailure::class.java) { store.removeOutput(removal.first, removal.second) }.code, "$removal")
        }
        assertTrue(Files.exists(other.resolve("manifest.json")))
        assertTrue(Files.exists(bare))
        assertEquals("user file", Files.readString(foreign))
        assertEquals("outside", Files.readString(outside))
    }

    @Test
    fun `a linked output is neither measured through nor deleted`() {
        val store = LocalChapterOutputStore(root)
        val external = Files.createDirectories(directory.resolve("protected"))
        Files.writeString(external.resolve("manifest.json"), manifest("job-link"))
        Files.write(external.resolve("000000__000000.png"), ByteArray(50))
        val link = manga.resolve("chapter-Chapter-job-link")
        link(link, external)

        assertEquals(0, store.usageBytes())
        assertEquals(
            "LINKED_STORAGE_PATH",
            assertThrows(FileFailure::class.java) { store.removeOutput(relative(link), "job-link") }.code,
        )
        assertEquals(manifest("job-link"), Files.readString(external.resolve("manifest.json")))
        assertEquals(50, Files.size(external.resolve("000000__000000.png")))
    }

    private fun link(
        link: Path,
        target: Path,
    ) {
        if (System.getProperty("os.name").startsWith("Windows")) {
            val process =
                ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).start()
            val result = process.inputStream.readAllBytes().toString(Charsets.UTF_8)
            check(process.waitFor() == 0) { result }
        } else {
            Files.createSymbolicLink(link, target)
        }
    }
}
