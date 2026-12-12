package app.mangahappiness.infrastructure.storage

import org.junit.jupiter.api.extension.AnnotatedElementContext
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.io.TempDirDeletionStrategy
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** Windows may report a nonempty parent briefly after deleting its last child. */
class RetryingTempDirDeletion : TempDirDeletionStrategy {
    override fun delete(
        root: Path,
        annotatedElementContext: AnnotatedElementContext,
        extensionContext: ExtensionContext,
    ): TempDirDeletionStrategy.DeletionResult {
        val target = root.toAbsolutePath().normalize()
        val temporary = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()
        require(target.parent == temporary && target.fileName.toString().startsWith("junit-"))
        repeat(20) { attempt ->
            try {
                deleteOwnedJUnitTree(target)
                return TempDirDeletionStrategy.DeletionResult.builder(root).build()
            } catch (error: IOException) {
                if (!System.getProperty("os.name").startsWith("Windows") || attempt == 19) throw error
                Thread.sleep(50)
            }
        }
        error("Unreachable")
    }
}

/** Windows junctions are reparse directories, so a plain Files.walk is insufficient. */
internal fun deleteOwnedJUnitTree(root: Path) {
    val target = root.toAbsolutePath().normalize()
    val temporary = Path.of(System.getProperty("java.io.tmpdir")).toRealPath()
    require(target.parent.toRealPath() == temporary && target.fileName.toString().startsWith("junit-"))
    if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return
    require(target.toRealPath().parent == temporary)
    val targetReal = target.toRealPath()

    fun remove(path: Path) {
        require(path.toAbsolutePath().normalize().startsWith(target))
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
