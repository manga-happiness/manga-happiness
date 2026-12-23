package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ChapterMove
import app.mangahappiness.application.models.FolderRename
import app.mangahappiness.application.ports.WorkFolderFiles
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputPlace
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import java.io.IOException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.ZipException

/** The work folders of `{download-directory}/library`, moved only by atomic renames of the volume. */
class LocalWorkFolderFiles(
    path: Path,
) : WorkFolderFiles {
    private val files = ChapterOutputFiles(path)
    private val library: Path = files.root.resolve(OutputPlace.LIBRARY)

    override fun names(): Set<String> {
        if (!Files.isDirectory(library, NOFOLLOW_LINKS)) return emptySet()
        return Files.newDirectoryStream(library).use { entries -> entries.mapTo(mutableSetOf()) { it.fileName.toString() } }
    }

    override fun endingWith(suffix: String): List<String> {
        if (!Files.isDirectory(library, NOFOLLOW_LINKS)) return emptyList()
        val found =
            Files.newDirectoryStream(library).use { entries ->
                entries.filter { it.fileName.toString().endsWith(suffix) && Files.isDirectory(it, NOFOLLOW_LINKS) }
            }
        return found.sortedWith(compareByDescending<Path> { !empty(it) }.thenBy { it.fileName.toString() }).map { it.fileName.toString() }
    }

    override fun rename(
        from: String,
        to: String,
    ): FolderRename {
        val source = folder(from)
        val target = folder(to)
        if (!Files.isDirectory(source, NOFOLLOW_LINKS)) {
            return if (Files.isDirectory(target, NOFOLLOW_LINKS)) FolderRename.RENAMED else FolderRename.ABSENT
        }
        // On a volume that ignores case, a change of case alone finds the folder itself at its new name.
        if (Files.exists(target, NOFOLLOW_LINKS) && !Files.isSameFile(source, target)) {
            if (!Files.isDirectory(target, NOFOLLOW_LINKS) || !empty(target)) return FolderRename.BOTH
            Files.delete(target)
        }
        Files.move(source, target, ATOMIC_MOVE)
        return FolderRename.RENAMED
    }

    override fun move(
        chapter: DownloadedChapter,
        folder: String,
    ): ChapterMove {
        val source = files.output(chapter.relativePath, chapter.id, chapter.cbz)
        val target = files.output(OutputPlace(folder, source.fileName.toString()).relativePath, chapter.id, chapter.cbz)
        if (!Files.exists(source, NOFOLLOW_LINKS)) {
            if (!Files.exists(target, NOFOLLOW_LINKS)) return ChapterMove.MISSING
            return if (names(target, chapter)) ChapterMove.MOVED else ChapterMove.OCCUPIED
        }
        if (Files.exists(target, NOFOLLOW_LINKS)) return ChapterMove.OCCUPIED
        Files.createDirectories(target.parent)
        files.rejectLinks(target.parent)
        Files.move(source, target, ATOMIC_MOVE)
        return ChapterMove.MOVED
    }

    override fun rewriting(id: String): Boolean =
        Files.exists(files.owned("${ChapterOutputFiles.PROCESSING}/${ChapterOutputRewriter.WORK_PREFIX}$id"), NOFOLLOW_LINKS)

    override fun removeEmpty(name: String) {
        try {
            Files.delete(folder(name))
        } catch (_: NoSuchFileException) {
            // Already gone.
        } catch (_: DirectoryNotEmptyException) {
            // Files the server did not register stay where their owner put them.
        } catch (_: IOException) {
            // A folder in use is only left behind, empty.
        }
    }

    private fun folder(name: String): Path {
        if (!OutputLayoutBusinessService.isFolder(name)) throw FileFailure("INVALID_OUTPUT_PATH")
        return files.owned("${OutputPlace.LIBRARY}/$name")
    }

    private fun empty(directory: Path): Boolean = Files.newDirectoryStream(directory).use { !it.iterator().hasNext() }

    /** Whether the output at [path] is [chapter]'s, by its manifest. */
    private fun names(
        path: Path,
        chapter: DownloadedChapter,
    ): Boolean =
        try {
            ManifestIdentity.downloadId(files.readManifest(path, chapter.cbz)) == chapter.id
        } catch (_: FileFailure) {
            false
        } catch (_: ZipException) {
            false
        }
}
