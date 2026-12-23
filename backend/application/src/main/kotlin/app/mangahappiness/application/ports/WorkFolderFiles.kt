package app.mangahappiness.application.ports

import app.mangahappiness.application.models.ChapterMove
import app.mangahappiness.application.models.FolderRename
import app.mangahappiness.domain.models.download.DownloadedChapter

/**
 * The work folders under `library/` on the disk. Everything moves by one atomic rename on the volume,
 * never by a copy, never over something that exists and never through a link. I/O failures propagate
 * and change nothing.
 */
interface WorkFolderFiles {
    /** The names of every folder under `library/`. */
    fun names(): Set<String>

    /** The names of the existing folders that end with [suffix], those holding outputs first. */
    fun endingWith(suffix: String): List<String>

    /** Renames the folder [from] to [to]. */
    fun rename(
        from: String,
        to: String,
    ): FolderRename

    /** Moves the output of [chapter] to the work folder [folder], keeping its name. */
    fun move(
        chapter: DownloadedChapter,
        folder: String,
    ): ChapterMove

    /** Whether a rewrite of the output of downloaded chapter [id] is running or waits to be settled. */
    fun rewriting(id: String): Boolean

    /** Deletes the folder [name] when it is empty. */
    fun removeEmpty(name: String)
}
