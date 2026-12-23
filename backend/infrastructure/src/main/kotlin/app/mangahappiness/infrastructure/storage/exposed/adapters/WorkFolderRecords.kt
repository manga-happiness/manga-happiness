package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.download.WorkFolderName
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkFoldersTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Work folders read and written inside the caller's transaction, so a change of a work's name or
 * membership asks for its folder's rename atomically with itself.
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
     * Asks for the folder of the library work [libraryId] to follow its new name [title], as a person
     * chose it. A work without a folder yet gets one named from its current name when it needs it.
     */
    fun retitle(
        libraryId: String,
        title: String,
    ) {
        val owner = WorkFolderOwner.Library(libraryId)
        val current = row(owner) ?: return
        val target = OutputLayoutBusinessService.folder(title, owner).takeIf { it != current(current) }
        WorkFoldersTable.update({ WorkFoldersTable.id eq current[WorkFoldersTable.id] }) {
            it[targetName] = target?.name
            it[targetSeries] = target?.series
        }
    }

    /**
     * Gives the library work [libraryId], called [title], the folder its source work [work] used
     * outside the library. When the library work already has a folder, the other one is forgotten and
     * its chapters move to it. False when the source work had no folder.
     */
    fun adopt(
        work: MangaIdentity,
        libraryId: String,
        title: String,
    ): Boolean {
        val provisional = row(WorkFolderOwner.Source(work)) ?: return false
        val owner = WorkFolderOwner.Library(libraryId)
        val key = provisional[WorkFoldersTable.id]
        if (row(owner) != null) {
            WorkFoldersTable.deleteWhere { WorkFoldersTable.id eq key }
            return true
        }
        val target = OutputLayoutBusinessService.folder(title, owner)
        WorkFoldersTable.update({ WorkFoldersTable.id eq key }) {
            it[WorkFoldersTable.libraryId] = libraryId
            it[sourceId] = null
            it[mangaId] = null
            it[targetName] = target.name
            it[targetSeries] = target.series
        }
        return true
    }

    fun domain(row: ResultRow): WorkFolder {
        val owner =
            row[WorkFoldersTable.libraryId]?.let(WorkFolderOwner::Library)
                ?: WorkFolderOwner.Source(
                    MangaIdentity(checkNotNull(row[WorkFoldersTable.sourceId]), checkNotNull(row[WorkFoldersTable.mangaId])),
                )
        val target = row[WorkFoldersTable.targetName]?.let { WorkFolderName(it, checkNotNull(row[WorkFoldersTable.targetSeries])) }
        return WorkFolder(owner, row[WorkFoldersTable.name], row[WorkFoldersTable.series], target)
    }

    private fun current(row: ResultRow) = WorkFolderName(row[WorkFoldersTable.name], row[WorkFoldersTable.series])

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
