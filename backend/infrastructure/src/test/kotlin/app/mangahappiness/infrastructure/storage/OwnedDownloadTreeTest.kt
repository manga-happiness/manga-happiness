package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class OwnedDownloadTreeTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `owned cleanup unlinks nested junction without traversing an external protected directory`() {
        // The real path: a Windows temporary directory may be named by its short (8.3) form, such as
        // RUNNER~1 on CI, which the tree would rightly refuse as differing from its real path.
        val root = directory.toRealPath().resolve("owned")
        val target = root.resolve("job")
        Files.createDirectories(target)
        val external = directory.resolve("protected")
        Files.createDirectories(external)
        val sentinel = external.resolve("sentinel.txt")
        Files.writeString(sentinel, "preserve external data")
        val link = target.resolve("junction")
        if (System.getProperty("os.name").startsWith("Windows")) {
            val process =
                ProcessBuilder(
                    "cmd",
                    "/c",
                    "mklink",
                    "/J",
                    link.toString(),
                    external.toString(),
                ).redirectErrorStream(true).start()
            val result = process.inputStream.readAllBytes().toString(Charsets.UTF_8)
            check(process.waitFor() == 0) { result }
        } else {
            Files.createSymbolicLink(link, external)
        }
        Files.writeString(target.resolve("partial.part"), "owned partial")
        OwnedDownloadTree(root).delete(target)
        assertFalse(Files.exists(target))
        assertEquals("preserve external data", Files.readString(sentinel))
        OwnedDownloadTree(root).delete(target)
        assertThrows(FileFailure::class.java) { OwnedDownloadTree(root).delete(root) }
        assertThrows(FileFailure::class.java) { OwnedDownloadTree(root).delete(external) }
    }
}
