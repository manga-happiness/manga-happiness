package app.mangahappiness.infrastructure.runtime.images

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

class ImageOverflowStoreTest {
    @TempDir
    lateinit var root: Path

    private val owned = "image-overflow-0123456789abcdef0123456789abcdef.tmp"

    private fun symlink(
        link: Path,
        target: Path,
    ): Boolean =
        try {
            Files.createSymbolicLink(link, target)
            true
        } catch (_: IOException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        }

    private fun junction(
        link: Path,
        target: Path,
    ): Boolean {
        if (!System.getProperty("os.name").startsWith("Windows")) return false
        val process =
            ProcessBuilder(
                "cmd",
                "/d",
                "/c",
                "mklink",
                "/J",
                link.toString(),
                target.toString(),
            ).redirectErrorStream(true).start()
        process.inputStream.readAllBytes()
        return process.waitFor() == 0 && Files.exists(link, NOFOLLOW_LINKS)
    }

    @Test
    fun `startup cleanup deletes only owned leftovers`() {
        val directory = Files.createDirectories(root.resolve("overflow"))
        Files.write(directory.resolve(owned), byteArrayOf(1, 2, 3))
        Files.write(directory.resolve("keep.txt"), byteArrayOf(1))
        Files.createDirectory(directory.resolve("image-overflow-ffffffffffffffffffffffffffffffff.tmp"))

        val store = ImageOverflowStore(directory) { 1024 }
        assertEquals(1, store.prepare())
        assertFalse(Files.exists(directory.resolve(owned)))
        assertTrue(Files.exists(directory.resolve("keep.txt")))
        assertTrue(Files.isDirectory(directory.resolve("image-overflow-ffffffffffffffffffffffffffffffff.tmp")))
    }

    @Test
    fun `startup creates a missing directory`() {
        val directory = root.resolve("a").resolve("overflow")
        assertEquals(0, ImageOverflowStore(directory) { 1024 }.prepare())
        assertTrue(Files.isDirectory(directory))
    }

    @Test
    fun `startup cleanup ignores owned-looking links and never follows them`() {
        val directory = Files.createDirectories(root.resolve("overflow"))
        val outside = Files.write(root.resolve("outside.bin"), byteArrayOf(9))
        val link = directory.resolve(owned)
        assumeTrue(symlink(link, outside), "symbolic links unavailable")

        ImageOverflowStore(directory) { 1024 }.prepare()
        assertTrue(Files.exists(outside))
        assertTrue(Files.isSymbolicLink(link))
    }

    @Test
    fun `a directory that is a symbolic link is refused`() {
        val target = Files.createDirectories(root.resolve("target"))
        Files.write(target.resolve(owned), byteArrayOf(1))
        val link = root.resolve("overflow")
        assumeTrue(symlink(link, target), "symbolic links unavailable")

        assertThrows(IOException::class.java) { ImageOverflowStore(link) { 1024 }.prepare() }
        assertTrue(Files.exists(target.resolve(owned)))
    }

    @Test
    fun `a directory that is a junction is refused`() {
        val target = Files.createDirectories(root.resolve("target"))
        Files.write(target.resolve(owned), byteArrayOf(1))
        val link = root.resolve("overflow")
        assumeTrue(junction(link, target), "junctions unavailable")
        try {
            assertThrows(IOException::class.java) { ImageOverflowStore(link) { 1024 }.prepare() }
            assertTrue(Files.exists(target.resolve(owned)))
        } finally {
            Files.deleteIfExists(link)
        }
    }

    @Test
    fun `files get fresh random names and the quota is shared`() {
        var quota = 100L
        val store = ImageOverflowStore(root.resolve("overflow")) { quota }
        assertThrows(IllegalStateException::class.java) { store.create() }
        store.prepare()
        val first = store.create()
        val second = store.create()
        assertNotEquals(first.path, second.path)
        assertTrue(
            first.path.fileName
                .toString()
                .matches(Regex("image-overflow-[0-9a-f]{32}\\.tmp")),
        )

        assertTrue(store.reserve(60))
        assertFalse(store.reserve(50))
        quota = 200
        assertTrue(store.reserve(50))
        store.release(110)
        assertEquals(0, store.usedBytes)

        store.delete(first)
        store.delete(second)
        assertFalse(Files.exists(first.path))
        assertFalse(Files.exists(second.path))
    }
}
