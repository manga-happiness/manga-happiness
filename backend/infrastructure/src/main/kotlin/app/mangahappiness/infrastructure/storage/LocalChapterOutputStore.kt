package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.stores.ChapterOutputStore
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Measures and deletes the final outputs `LocalChapterProcessor` promotes under `{download-directory}/library`.
 * An output is deleted only at a place of the processor's layout whose manifest names its downloaded
 * chapter; links and junctions are never followed.
 */
class LocalChapterOutputStore(
    path: Path,
) : ChapterOutputStore {
    private val root: Path
    private val library: Path

    init {
        val absolute = path.toAbsolutePath().normalize()
        Files.createDirectories(absolute)
        // Same root as LocalChapterProcessor, so recorded output paths compare equal.
        root = absolute.toRealPath(NOFOLLOW_LINKS)
        library = root.resolve("library")
    }

    override fun usageBytes(): Long = if (linked(library)) 0 else size(library)

    override fun removeOutput(
        relativePath: String,
        downloadId: String,
    ): Long = removeVerifiedOutput(relativePath, downloadId)

    internal fun removeRestoredOutput(relativePath: String): Long = removeVerifiedOutput(relativePath, null)

    private fun removeVerifiedOutput(
        relativePath: String,
        expectedId: String?,
    ): Long {
        if (expectedId != null && !expectedId.matches(DOWNLOAD_ID)) throw FileFailure("INVALID_STORAGE_ID")
        val place = OutputLayoutBusinessService.place(relativePath) ?: throw FileFailure("INVALID_STORAGE_PATH")
        val name = place.output
        val cbz = name.endsWith(".cbz")
        if (expectedId != null && !OutputLayoutBusinessService.isOutput(name, expectedId, cbz)) throw FileFailure("INVALID_STORAGE_PATH")
        val output = library.resolve(place.folder).resolve(name).normalize()
        if (!output.startsWith(library) || output.parent?.parent != library) throw FileFailure("INVALID_STORAGE_PATH")
        if (linked(output.parent) || linked(library)) throw FileFailure("LINKED_STORAGE_PATH")
        val attributes =
            try {
                Files.readAttributes(output, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return 0
            }
        if (attributes.isSymbolicLink || attributes.isOther) throw FileFailure("LINKED_STORAGE_PATH")
        if (cbz != attributes.isRegularFile || (!cbz && !attributes.isDirectory)) throw FileFailure("OUTPUT_CONFLICT")
        val downloadId = manifestDownloadId(output, cbz)
        if (downloadId == null || !downloadId.matches(DOWNLOAD_ID) || !OutputLayoutBusinessService.isOutput(name, downloadId, cbz) ||
            (expectedId != null && downloadId != expectedId)
        ) {
            throw FileFailure("OUTPUT_CONFLICT")
        }
        val freed = size(output)
        OwnedDownloadTree(root).delete(output)
        removeEmpty(output.parent)
        return freed
    }

    private fun manifestDownloadId(
        output: Path,
        cbz: Boolean,
    ): String? {
        val bytes =
            try {
                if (cbz) {
                    ZipFile(output.toFile()).use { zip ->
                        val entry = zip.getEntry(MANIFEST) ?: return null
                        zip.getInputStream(entry).use { it.readNBytes(MANIFEST_LIMIT + 1) }
                    }
                } else {
                    val manifest = output.resolve(MANIFEST)
                    if (!Files.isRegularFile(manifest, NOFOLLOW_LINKS)) return null
                    Files.newInputStream(manifest, NOFOLLOW_LINKS).use { it.readNBytes(MANIFEST_LIMIT + 1) }
                }
            } catch (_: ZipException) {
                return null
            }
        if (bytes.size > MANIFEST_LIMIT) return null
        return runCatching {
            val manifest = JsonValues.parse(bytes.toString(Charsets.UTF_8))
            if (!ComicInfoEntry.verify(output, cbz, ComicInfoEntry.declared(manifest))) return null
            ManifestIdentity.downloadId(manifest)
        }.getOrNull()
    }

    /** Sum of regular files below [path], skipping links, junctions and unfinished `.part` files. */
    private fun size(path: Path): Long {
        val attributes =
            try {
                Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return 0
            }
        return when {
            attributes.isSymbolicLink || attributes.isOther -> {
                0
            }

            attributes.isRegularFile -> {
                if (path.fileName.toString().endsWith(PARTIAL)) 0 else attributes.size()
            }

            attributes.isDirectory -> {
                try {
                    Files.newDirectoryStream(path).use { children -> children.sumOf(::size) }
                } catch (_: NoSuchFileException) {
                    0
                }
            }

            else -> {
                0
            }
        }
    }

    private fun linked(path: Path): Boolean {
        if (!Files.exists(path, NOFOLLOW_LINKS)) return false
        return Files.isSymbolicLink(path) || path.toRealPath() != path ||
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isOther
    }

    private fun removeEmpty(directory: Path) {
        try {
            Files.newDirectoryStream(directory).use { if (it.iterator().hasNext()) return }
            Files.delete(directory)
        } catch (_: IOException) {
            // A folder still in use by another output, or already removed, is left as it is.
        }
    }

    private companion object {
        val DOWNLOAD_ID = Regex("[A-Za-z0-9-]{1,128}")
        const val MANIFEST = "manifest.json"
        const val MANIFEST_LIMIT = 32 * 1024 * 1024
        const val PARTIAL = ".part"
    }
}
