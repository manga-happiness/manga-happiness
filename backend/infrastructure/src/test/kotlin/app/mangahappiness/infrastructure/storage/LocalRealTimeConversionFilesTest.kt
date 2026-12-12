package app.mangahappiness.infrastructure.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** The folder of real-time conversion files: private names, deletion by stem and the startup cleanup. */
class LocalRealTimeConversionFilesTest {
    @TempDir lateinit var directory: Path

    private val folder: Path by lazy { directory.resolve("conversions") }

    private fun names(): List<String> = Files.list(folder).use { files -> files.map { it.fileName.toString() }.sorted().toList() }

    @Test
    fun `each file gets a new random name in the folder, and discarding it removes only its stem`() {
        val files = LocalRealTimeConversionFiles(folder).also { assertEquals(0, it.prepare()) }
        val first = files.create("webp")
        val second = files.create("webp")
        assertNotEquals(first, second)
        assertEquals(folder.toAbsolutePath().normalize(), first.parent)
        assertTrue(first.fileName.toString().matches(Regex("[0-9a-f]{32}\\.webp")))
        assertEquals(0L, Files.size(first))
        // What the engine writes next to the first file goes with it.
        val stem = first.fileName.toString().substringBefore('.')
        Files.write(folder.resolve("$stem-converted.jpg"), byteArrayOf(1))
        files.discard(first)
        assertEquals(listOf(second.fileName.toString()), names())
        // A file elsewhere is never touched.
        val outside = Files.write(directory.resolve("$stem.webp"), byteArrayOf(1))
        files.discard(outside)
        assertTrue(Files.exists(outside))
        files.discard(second)
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun `files are created only once the folder is prepared, with a plain extension`() {
        val files = LocalRealTimeConversionFiles(folder)
        assertThrows<IllegalStateException> { files.create("jpg") }
        files.prepare()
        assertThrows<IllegalArgumentException> { files.create("../x") }
    }

    @Test
    fun `a folder that is a file is refused`() {
        Files.write(directory.resolve("conversions"), byteArrayOf(1))
        assertThrows<IOException> { LocalRealTimeConversionFiles(folder).prepare() }
        assertFalse(Files.isDirectory(folder))
    }
}
