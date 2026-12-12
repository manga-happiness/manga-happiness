package app.mangahappiness.server.routes.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant

class StaticFilesTest {
    @TempDir
    lateinit var directory: Path

    /** The real path: a Windows short (8.3) temporary name, such as RUNNER~1 on CI, is refused as linked. */
    private val temp: Path get() = directory.toRealPath()

    @Test
    fun `resolves known files and variants without retaining misses or traversal paths`() {
        val root = Files.createDirectory(temp.resolve("browser"))
        val files = StaticFiles(root.toString())
        Files.writeString(root.resolve("main.js"), "original")
        Files.writeString(root.resolve("main.js.br"), "br")
        Files.writeString(root.resolve("archive.gz"), "independent gzip file")
        Files.writeString(temp.resolve("outside.js"), "outside")

        for (path in listOf("../outside.js", "media/../../outside.js", "./main.js", "media//main.js", "media\\main.js", "x:main.js")) {
            assertNull(files.resolve(path, null), path)
        }
        repeat(1_000) { assertNull(files.resolve("missing-$it.js", "gzip, br")) }
        assertEquals(0, files.cachedTagCount)
        assertNull(files.resolve("main.js.br", null))
        val plain = checkNotNull(files.resolve("main.js", null))
        val brotli = checkNotNull(files.resolve("main.js", "br"))
        assertEquals("original", plain.text())
        assertEquals("br", brotli.text())
        assertEquals(2L, brotli.length)
        assertEquals(plain.etag.dropLast(1) + "-br\"", brotli.etag)
        assertEquals(1, files.cachedTagCount)
        assertEquals("independent gzip file", checkNotNull(files.resolve("archive.gz", null)).text())
    }

    @Test
    fun `rejects linked files and linked ancestor directories`() {
        val root = Files.createDirectory(temp.resolve("browser"))
        val outside = Files.createDirectory(temp.resolve("outside"))
        val foreign = Files.writeString(outside.resolve("outside.js"), "outside")
        try {
            Files.createSymbolicLink(root.resolve("evil.js"), foreign)
            Files.createSymbolicLink(root.resolve("media"), outside)
        } catch (error: IOException) {
            assumeTrue(false, "Symbolic link creation is unavailable: ${error.javaClass.simpleName}")
        }
        val files = StaticFiles(root.toString())
        assertNull(files.resolve("evil.js", null))
        assertNull(files.resolve("media/outside.js", null))
        assertEquals(0, files.cachedTagCount)
    }

    @Test
    fun `caches the original tag until its size or modified time changes`() {
        val files = StaticFiles(temp.toString())
        val path = Files.writeString(temp.resolve("index.html"), "first")
        val originalTime = Files.getLastModifiedTime(path)
        val first = checkNotNull(files.resolve("index.html", null)).etag
        assertEquals(first, checkNotNull(files.resolve("index.html", null)).etag)

        Files.writeString(path, "other")
        Files.setLastModifiedTime(path, originalTime)
        assertEquals(first, checkNotNull(files.resolve("index.html", null)).etag)

        Files.setLastModifiedTime(path, FileTime.from(Instant.now().plusSeconds(5)))
        val second = checkNotNull(files.resolve("index.html", null)).etag
        assertNotEquals(first, second)
        val secondTime = Files.getLastModifiedTime(path)
        Files.writeString(path, "longer index")
        Files.setLastModifiedTime(path, secondTime)
        assertNotEquals(second, checkNotNull(files.resolve("index.html", null)).etag)
    }

    @Test
    fun `opens a bundled classpath resource and keeps its tag`() {
        val files = StaticFiles("")
        val path = "static-delivery-fixture.txt"
        val first = checkNotNull(files.resolve(path, null))
        val content = first.text()
        assertEquals("Bundled frontend fixture.", content.trimEnd())
        assertEquals(content.toByteArray().size.toLong(), first.length)
        assertEquals(first.etag, checkNotNull(files.resolve(path, null)).etag)
        assertEquals(1, files.cachedTagCount)
    }

    @Test
    fun `drops tags for files removed by a development rebuild`() {
        val files = StaticFiles(temp.toString())
        val first = Files.writeString(temp.resolve("main-old.js"), "old build")
        checkNotNull(files.resolve("main-old.js", null))
        Files.delete(first)
        Files.writeString(temp.resolve("main-new.js"), "new build")
        checkNotNull(files.resolve("main-new.js", null))
        assertEquals(1, files.cachedTagCount)
    }

    private fun StaticRepresentation.text(): String = open().bufferedReader().use { it.readText() }
}
