package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** Deletes only named application-owned trees; never traverses symlinks or Windows junctions. */
internal class OwnedDownloadTree(
    path: Path,
) {
    private val root = path.toAbsolutePath().normalize()

    fun delete(target: Path) {
        val owned = target.toAbsolutePath().normalize()
        if (owned == root || !owned.startsWith(root)) throw FileFailure("INVALID_STORAGE_PATH")
        var parent: Path? = owned.parent
        while (parent != null && parent.startsWith(root)) {
            if (Files.exists(parent, NOFOLLOW_LINKS) &&
                (Files.isSymbolicLink(parent) || parent.toRealPath() != parent)
            ) {
                throw FileFailure("LINKED_STORAGE_PATH")
            }
            if (parent == root) break
            parent = parent.parent
        }
        remove(owned)
    }

    private fun remove(path: Path) {
        if (!Files.exists(path, NOFOLLOW_LINKS)) return
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (attributes.isSymbolicLink || attributes.isOther) {
            Files.delete(path)
            return
        }
        val actual = path.toRealPath()
        if (actual != path || !actual.startsWith(root)) {
            Files.delete(path)
            return
        }
        if (attributes.isDirectory) Files.newDirectoryStream(path).use { children -> children.forEach(::remove) }
        Files.delete(path)
    }
}
