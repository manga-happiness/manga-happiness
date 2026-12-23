package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.WorkFolderStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkFolderMovesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkFoldersTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll

/** Short transactions over `work_folders` and `work_folder_moves`. */
internal class WorkFolderPersistenceAdapter(
    private val db: BusinessDatabase,
    private val events: WorkFolderEvents = WorkFolderEvents(db),
) : WorkFolderStore {
    override fun onWaiting(listener: () -> Unit) = events.listen(listener)

    override fun waiting(): List<DownloadedChapter> =
        db.read {
            WorkFolderMovesTable
                .join(DownloadedChaptersTable, JoinType.INNER, WorkFolderMovesTable.downloadId, DownloadedChaptersTable.downloadId)
                .select(DownloadedChaptersTable.columns)
                .orderBy(DownloadedChaptersTable.createdAt to SortOrder.DESC, DownloadedChaptersTable.id to SortOrder.DESC)
                .map(DownloadedChapterRecords::domain)
        }

    override fun settled(ids: Collection<String>) {
        if (ids.isEmpty()) return
        db.write {
            ids.chunked(500).forEach { chunk ->
                val placed =
                    DownloadedChaptersTable
                        .selectAll()
                        .where { DownloadedChaptersTable.downloadId inList chunk }
                        .map(DownloadedChapterRecords::domain)
                        .filter(WorkFolderRecords::inPlace)
                        .map { it.id }
                WorkFolderMovesTable.deleteWhere { WorkFolderMovesTable.downloadId inList placed }
            }
        }
    }

    override fun forget(id: String) {
        db.write { WorkFolderMovesTable.deleteWhere { WorkFolderMovesTable.downloadId eq id } }
    }

    override fun owner(
        libraryId: String?,
        work: MangaIdentity,
    ): WorkFolderOwner = db.read { WorkFolderRecords.owner(libraryId, work) }

    override fun folder(owner: WorkFolderOwner): WorkFolder? = db.read { WorkFolderRecords.row(owner)?.let(WorkFolderRecords::domain) }

    override fun folders(): List<WorkFolder> =
        db.read { WorkFoldersTable.selectAll().orderBy(WorkFoldersTable.id to SortOrder.ASC).map(WorkFolderRecords::domain) }

    override fun create(folder: WorkFolder): WorkFolder? =
        db.write {
            val owner = folder.owner
            WorkFolderRecords.row(owner)?.let { return@write WorkFolderRecords.domain(it) }
            if (owner is WorkFolderOwner.Library &&
                ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq owner.libraryId }.empty()
            ) {
                return@write null
            }
            WorkFoldersTable.insert {
                it[libraryId] = (owner as? WorkFolderOwner.Library)?.libraryId
                it[sourceId] = (owner as? WorkFolderOwner.Source)?.work?.sourceId
                it[mangaId] = (owner as? WorkFolderOwner.Source)?.work?.mangaId
                it[name] = folder.name
                it[series] = folder.series
            }
            folder
        }

    override fun title(libraryId: String): String? =
        db.read {
            ServerLibraryEntriesTable
                .select(ServerLibraryEntriesTable.title)
                .where { ServerLibraryEntriesTable.libraryId eq libraryId }
                .singleOrNull()
                ?.get(ServerLibraryEntriesTable.title)
        }
}
