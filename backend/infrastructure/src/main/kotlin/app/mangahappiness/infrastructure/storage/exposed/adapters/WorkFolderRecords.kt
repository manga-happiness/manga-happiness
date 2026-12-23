package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkFolderMovesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkFoldersTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Work folders read and written inside the caller's transaction, so an action that leaves chapters
 * outside the folder of their work records it atomically with itself.
 */
internal object WorkFolderRecords {
    fun row(owner: WorkFolderOwner): ResultRow? = WorkFoldersTable.selectAll().where { of(owner) }.singleOrNull()

    /** The work a download belongs to: its library work while it exists, else the one bound to [work], else [work]. */
    fun owner(
        libraryId: String?,
        work: MangaIdentity,
    ): WorkFolderOwner {
        val linked =
            libraryId?.takeIf { id ->
                ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq id }.any()
            }
        return (linked ?: LibraryWorks.boundLibraryId(work.sourceId, work.mangaId))?.let(WorkFolderOwner::Library)
            ?: WorkFolderOwner.Source(work)
    }

    /**
     * The library work [libraryId] took the downloads of the source work [work]: the folder those used
     * outside the library is forgotten, and the chapters outside the folder of the library work wait to
     * be put in it. Answers whether any does.
     */
    fun join(
        work: MangaIdentity,
        libraryId: String,
    ): Boolean {
        WorkFoldersTable.deleteWhere { of(WorkFolderOwner.Source(work)) }
        val outside =
            DownloadedChaptersTable
                .selectAll()
                .where { DownloadedChaptersTable.libraryId eq libraryId }
                .map(DownloadedChapterRecords::domain)
                .filterNot(::inPlace)
        outside.forEach { wait(it.id) }
        return outside.isNotEmpty()
    }

    /** Leaves [chapter], just recorded, waiting when its output is not in the folder of its work. */
    fun waitUnlessInPlace(chapter: DownloadedChapter) {
        if (!inPlace(chapter)) wait(chapter.id)
    }

    /** Whether the downloaded chapter [id] waits to be put in the folder of its work. */
    fun waits(id: String): Boolean = WorkFolderMovesTable.selectAll().where { WorkFolderMovesTable.downloadId eq id }.any()

    private fun wait(id: String) {
        WorkFolderMovesTable.insertIgnore { it[downloadId] = id }
    }

    /** Whether the output of [chapter] is in the recorded folder of its work. */
    fun inPlace(chapter: DownloadedChapter): Boolean {
        val folder = row(owner(chapter.libraryId, MangaIdentity(chapter.sourceId, chapter.mangaId))) ?: return false
        return OutputLayoutBusinessService.place(chapter.relativePath)?.folder == folder[WorkFoldersTable.name]
    }

    fun domain(row: ResultRow): WorkFolder {
        val owner =
            row[WorkFoldersTable.libraryId]?.let(WorkFolderOwner::Library)
                ?: WorkFolderOwner.Source(
                    MangaIdentity(checkNotNull(row[WorkFoldersTable.sourceId]), checkNotNull(row[WorkFoldersTable.mangaId])),
                )
        return WorkFolder(owner, row[WorkFoldersTable.name], row[WorkFoldersTable.series])
    }

    private fun of(owner: WorkFolderOwner): Op<Boolean> =
        when (owner) {
            is WorkFolderOwner.Library -> {
                WorkFoldersTable.libraryId eq owner.libraryId
            }

            is WorkFolderOwner.Source -> {
                (WorkFoldersTable.sourceId eq owner.work.sourceId) and
                    (WorkFoldersTable.mangaId eq owner.work.mangaId)
            }
        }
}
