package app.mangahappiness.domain.models.download

import app.mangahappiness.domain.models.progress.ChapterIdentity

/**
 * A chapter with final files the platform produced in the download folder: the only record that
 * links a chapter to its files, apart from the download jobs. [id] is the id of what produced it
 * (the job of a download, a new id for an import), which names the output and its manifest.
 *
 * [chapterKey] is the key the durable list of [libraryId] gives the chapter, including when the
 * chapter entered the list after the download; a chapter of a work outside the library, or one the
 * list does not have, has none and is identified by its source identity. A work has at most one
 * downloaded chapter per key, and one per identity among those without a key.
 *
 * [relativePath] is the output under the download folder (`library/<work folder>/<output>`).
 */
data class DownloadedChapter(
    val id: String,
    val libraryId: String?,
    val chapterKey: String?,
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val chapterNumber: String?,
    val mangaTitle: String,
    val chapterName: String,
    val relativePath: String,
    val format: OutputFormat,
    val fileCount: Int,
    val bytes: Long,
    val origin: DownloadOrigin,
    val createdAt: Long,
) {
    init {
        require(chapterKey == null || libraryId != null) { "A chapter key belongs to a library work" }
    }

    val identity: ChapterIdentity get() = ChapterIdentity(sourceId, mangaId, chapterId)

    val cbz: Boolean get() = format == OutputFormat.CBZ

    /** The chapter this download belongs to: its key, or its source identity without one. */
    val group: ChapterGroup get() = chapterKey?.let(ChapterGroup::Keyed) ?: ChapterGroup.Unkeyed(identity)
}
