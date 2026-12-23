package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.WorkFolderStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.OutputPlace
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadCandidatesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.OutputRemovalsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkFoldersTable
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.LikePattern
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** Short transactions over `work_folders` and the paths recorded under each folder. */
internal class WorkFolderPersistenceAdapter(
    private val db: BusinessDatabase,
    private val events: WorkFolderEvents = WorkFolderEvents(db),
) : WorkFolderStore {
    override fun revision(): Long = events.revision()

    override fun owner(
        libraryId: String?,
        work: MangaIdentity,
    ): WorkFolderOwner = db.read { WorkFolderRecords.owner(libraryId, work) }

    override fun folder(owner: WorkFolderOwner): WorkFolder? = db.read { WorkFolderRecords.row(owner)?.let(WorkFolderRecords::domain) }

    override fun folders(): List<WorkFolder> =
        db.read { WorkFoldersTable.selectAll().orderBy(WorkFoldersTable.id to SortOrder.ASC).map(WorkFolderRecords::domain) }

    override fun pending(): List<WorkFolder> =
        db.read {
            WorkFoldersTable
                .selectAll()
                .where { WorkFoldersTable.targetName.isNotNull() }
                .orderBy(WorkFoldersTable.id to SortOrder.ASC)
                .map(WorkFolderRecords::domain)
        }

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
                it[targetName] = null
                it[targetSeries] = null
            }
            folder.copy(target = null)
        }

    override fun renamed(
        folder: WorkFolder,
        movedPaths: Boolean,
    ): Boolean =
        db.write {
            val target = requireNotNull(folder.target) { "The folder has no pending rename" }
            val row = WorkFolderRecords.row(folder.owner) ?: return@write false
            if (WorkFolderRecords.domain(row) != folder) return@write false
            WorkFoldersTable.update({ WorkFoldersTable.id eq row[WorkFoldersTable.id] }) {
                it[name] = target.name
                it[series] = target.series
                it[targetName] = null
                it[targetSeries] = null
            }
            if (movedPaths && target.name != folder.name) {
                val from = "${OutputPlace.LIBRARY}/${folder.name}/"
                val to = "${OutputPlace.LIBRARY}/${target.name}/"
                follow(DownloadedChaptersTable, DownloadedChaptersTable.id, DownloadedChaptersTable.relativePath, from, to)
                follow(DownloadCandidatesTable, DownloadCandidatesTable.id, DownloadCandidatesTable.outputPath, from, to)
                follow(OutputRemovalsTable, OutputRemovalsTable.id, OutputRemovalsTable.relativePath, from, to)
            }
            true
        }

    override fun titles(libraryIds: Collection<String>): Map<String, String> =
        db.read {
            libraryIds
                .distinct()
                .chunked(500)
                .flatMap { chunk ->
                    ServerLibraryEntriesTable
                        .select(ServerLibraryEntriesTable.libraryId, ServerLibraryEntriesTable.title)
                        .where { ServerLibraryEntriesTable.libraryId inList chunk }
                        .map { it[ServerLibraryEntriesTable.libraryId] to it[ServerLibraryEntriesTable.title] }
                }.toMap()
        }

    /** Replaces the folder [from] by [to] in every path of [path] under it. */
    private fun <T : Table> follow(
        table: T,
        key: Column<Int>,
        path: Column<String>,
        from: String,
        to: String,
    ) {
        val recorded =
            table
                .select(key, path)
                .where { path like (LikePattern.ofLiteral(from) + "%") }
                .map { it[key] to it[path] }
        for ((id, value) in recorded) {
            // LIKE ignores the case of ASCII letters; only the exact folder follows.
            if (value.startsWith(from)) table.update({ key eq id }) { it[path] = to + value.removePrefix(from) }
        }
    }
}
