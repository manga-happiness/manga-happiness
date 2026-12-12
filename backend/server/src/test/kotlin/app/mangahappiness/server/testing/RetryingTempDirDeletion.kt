package app.mangahappiness.server.testing

import org.junit.jupiter.api.extension.AnnotatedElementContext
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.io.TempDirDeletionStrategy
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * Deletes a JUnit temporary directory, retrying on Windows: a file deleted while another handle
 * still has it open (SQLite WAL files, a child process that just ended) stays "delete pending" for a
 * moment, so its directory reports itself not empty although nothing is left in it. Elsewhere the
 * first failure is final.
 */
class RetryingTempDirDeletion : TempDirDeletionStrategy {
    override fun delete(
        root: Path,
        annotatedElementContext: AnnotatedElementContext,
        extensionContext: ExtensionContext,
    ): TempDirDeletionStrategy.DeletionResult {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val deadline = System.nanoTime() + DEADLINE_NANOS
        var pause = FIRST_PAUSE_MILLIS
        while (true) {
            try {
                deleteOwnedTree(root)
                return TempDirDeletionStrategy.DeletionResult.builder(root).build()
            } catch (error: IOException) {
                if (!windows || System.nanoTime() > deadline) throw error
                Thread.sleep(pause)
                pause = (pause * 2).coerceAtMost(MAX_PAUSE_MILLIS)
            }
        }
    }

    private companion object {
        const val DEADLINE_NANOS = 15_000_000_000L
        const val FIRST_PAUSE_MILLIS = 25L
        const val MAX_PAUSE_MILLIS = 500L

        /** Deletes [root], a `junit-*` directory of the system temporary folder, without following links or junctions. */
        fun deleteOwnedTree(root: Path) {
            val target = root.toAbsolutePath().normalize()
            val temporary = Path.of(System.getProperty("java.io.tmpdir")).toRealPath()
            require(target.parent.toRealPath() == temporary && target.fileName.toString().startsWith("junit-"))
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return
            val targetReal = target.toRealPath()

            fun remove(path: Path) {
                val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                if (attributes.isSymbolicLink || attributes.isOther || !path.toRealPath().startsWith(targetReal)) {
                    Files.deleteIfExists(path)
                    return
                }
                if (attributes.isDirectory) Files.newDirectoryStream(path).use { children -> children.forEach(::remove) }
                Files.deleteIfExists(path)
            }
            remove(target)
        }
    }
}
