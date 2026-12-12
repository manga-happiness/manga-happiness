package app.mangahappiness.infrastructure.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class RetryingTempDirDeletionTest {
    @Test
    fun `owned temporary cleanup unlinks a Windows junction without traversing its external target`() {
        val temporary = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()
        val root = Files.createTempDirectory(temporary, "junit-link-cleanup-")
        val external = Files.createTempDirectory(temporary, "protected-sdk-fixture-")
        val sentinel = external.resolve("sentinel.txt")
        val link = root.resolve("sdk-link")
        Files.writeString(sentinel, "preserve external SDK files")
        try {
            val process =
                ProcessBuilder(
                    "node",
                    "--input-type=module",
                    "-e",
                    "import { symlinkSync } from 'node:fs'; symlinkSync(process.argv[1], process.argv[2], 'junction');",
                    external.toString(),
                    link.toString(),
                ).redirectErrorStream(true).start()
            assertTrue(process.waitFor(10, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue(), process.inputStream.bufferedReader().readText())
            deleteOwnedJUnitTree(root)
            assertFalse(Files.exists(root, LinkOption.NOFOLLOW_LINKS))
            assertEquals("preserve external SDK files", Files.readString(sentinel))
        } finally {
            Files.deleteIfExists(link)
            Files.deleteIfExists(root)
            Files.deleteIfExists(sentinel)
            Files.deleteIfExists(external)
        }
    }

    @Test
    fun `cleanup refuses an unowned directory before removing files`() {
        val root = Files.createTempDirectory("protected-sdk-fixture-")
        val sentinel = root.resolve("sentinel.txt")
        Files.writeString(sentinel, "preserve")
        try {
            assertThrows(IllegalArgumentException::class.java) { deleteOwnedJUnitTree(root) }
            assertEquals("preserve", Files.readString(sentinel))
        } finally {
            Files.deleteIfExists(sentinel)
            Files.deleteIfExists(root)
        }
    }
}
