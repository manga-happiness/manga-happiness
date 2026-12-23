package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.ServerWorkRemovalStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterProgressTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.JobsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.PendingRemovalsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryAliasesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceJobCleanupTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class ServerWorkRemovalPersistenceAdapter(
    private val db: BusinessDatabase,
    private val library: LibraryRepository,
    private val events: QueueEventWriter,
    private val chapterUpdates: ChapterUpdateEvents? = null,
) : ServerWorkRemovalStore {
    override fun begin(libraryId: String): List<DownloadJob>? =
        db.write {
            val entry = entry(libraryId) ?: return@write null
            val work = work(entry)
            availableCleanup(work.jobs)
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.id eq entry[ServerLibraryEntriesTable.id] }) {
                it[removalPending] = true
            }
            val now = System.currentTimeMillis()
            work.jobs.map { job ->
                if (job.status.terminal) return@map job
                val cancelled = job.copy(status = JobStatus.CANCELLED, revision = job.revision + 1, updatedAt = now, interventionId = null)
                JobsTable.update({ JobsTable.externalId eq job.id }) {
                    it[status] = cancelled.status.name
                    it[revision] = cancelled.revision
                    it[updatedAt] = cancelled.updatedAt
                    it[interventionId] = null
                }
                events.append("job", job.id)
                chapterUpdates?.changed(libraryId)
                cancelled
            }
        }

    override fun finish(
        libraryId: String,
        cleanedJobIds: Set<String>,
    ) = db.write {
        val entry = entry(libraryId) ?: return@write
        check(entry[ServerLibraryEntriesTable.removalPending])
        val work = work(entry)
        if (work.jobs.any { it.id !in cleanedJobIds }) throw QueueFailure("LIBRARY_REMOVAL_PENDING")
        for (identity in work.identities) {
            ChapterProgressTable.deleteWhere {
                (ChapterProgressTable.sourceId eq identity.sourceId) and (ChapterProgressTable.mangaId eq identity.mangaId)
            }
            PendingRemovalsTable.deleteWhere {
                (PendingRemovalsTable.sourceId eq identity.sourceId) and (PendingRemovalsTable.mangaId eq identity.mangaId)
            }
        }
        for (keys in work.keys.chunked(500)) {
            ChapterProgressTable.deleteWhere { ChapterProgressTable.chapterKey inList keys }
            PendingRemovalsTable.deleteWhere { PendingRemovalsTable.chapterKey inList keys }
        }
        for (cleanup in availableCleanup(work.jobs).chunked(500)) {
            SourceJobCleanupTable.deleteWhere { SourceJobCleanupTable.id inList cleanup }
        }
        for (batch in work.jobs.chunked(500)) {
            val ids = batch.map { it.id }
            JobsTable.deleteWhere { JobsTable.externalId inList ids }
            batch.forEach { events.append("job", it.id) }
        }
        // Downloaded chapters of the work (linked, or of its upstream works without a link) go first,
        // their outputs recorded for removal, since they keep the entry from being deleted.
        val time = System.currentTimeMillis()
        val downloaded =
            DownloadedChaptersTable
                .selectAll()
                .where { DownloadedChaptersTable.libraryId eq libraryId }
                .map(DownloadedChapterRecords::domain) +
                work.identities.flatMap { identity ->
                    DownloadedChaptersTable
                        .selectAll()
                        .where {
                            DownloadedChaptersTable.libraryId.isNull() and (DownloadedChaptersTable.sourceId eq identity.sourceId) and
                                (DownloadedChaptersTable.mangaId eq identity.mangaId)
                        }.map(DownloadedChapterRecords::domain)
                }
        for (chapter in downloaded.distinctBy { it.id }) {
            DownloadedChaptersTable.deleteWhere { DownloadedChaptersTable.downloadId eq chapter.id }
            DownloadedChapterRecords.enqueueRemoval(chapter.relativePath, chapter.id, WORK_REMOVED, time)
            events.append("downloaded", chapter.id)
        }
        // So do the copies of its chapters still waiting to be compared.
        DownloadedChapterRecords.removeCandidates(time, WORK_REMOVED) { chapter ->
            chapter.libraryId == libraryId ||
                (chapter.libraryId == null && MangaIdentity(chapter.sourceId, chapter.mangaId) in work.identities)
        }
        library.removeById(libraryId)
    }

    private fun entry(libraryId: String): ResultRow? =
        ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq libraryId }.singleOrNull()

    private fun work(entry: ResultRow): Work {
        val libraryId = entry[ServerLibraryEntriesTable.libraryId]
        val rows =
            ServerLibraryChaptersTable
                .selectAll()
                .where { ServerLibraryChaptersTable.libraryId eq libraryId }
                .orderBy(ServerLibraryChaptersTable.position to SortOrder.ASC)
                .toList()
        val identities =
            buildSet {
                val snapshot = CatalogJson.details(entry[ServerLibraryEntriesTable.snapshotJson]).manga.reference
                add(MangaIdentity(snapshot.sourceId, snapshot.id))
                val boundSource = entry[ServerLibraryEntriesTable.sourceId]
                if (boundSource != null) add(MangaIdentity(boundSource, checkNotNull(entry[ServerLibraryEntriesTable.mangaId])))
                ServerLibraryAliasesTable
                    .selectAll()
                    .where { ServerLibraryAliasesTable.libraryId eq libraryId }
                    .orderBy(ServerLibraryAliasesTable.id to SortOrder.ASC)
                    .forEach { add(MangaIdentity(it[ServerLibraryAliasesTable.sourceId], it[ServerLibraryAliasesTable.mangaId])) }
                rows.forEach {
                    val chapter = CatalogJson.chapter(it[ServerLibraryChaptersTable.chapterJson])
                    add(MangaIdentity(chapter.reference.sourceId, chapter.mangaId))
                }
            }.filter { identity ->
                val owner = LibraryWorks.libraryId(identity.sourceId, identity.mangaId)
                owner == null || owner == libraryId
            }
        val keys = rows.mapNotNullTo(mutableSetOf()) { it[ServerLibraryChaptersTable.chapterKey] }
        val owned =
            buildList {
                addAll(jobs { JobsTable.libraryId eq libraryId })
                keys.chunked(500).forEach { chunk -> addAll(jobs { JobsTable.libraryId.isNull() and (JobsTable.chapterKey inList chunk) }) }
                identities.forEach { identity ->
                    addAll(
                        jobs {
                            JobsTable.libraryId.isNull() and (JobsTable.sourceId eq identity.sourceId) and
                                (JobsTable.mangaId eq identity.mangaId)
                        },
                    )
                }
            }.distinctBy { it.id }
        keys += owned.mapNotNull { it.chapterKey }
        return Work(identities, keys, owned)
    }

    private fun jobs(condition: () -> Op<Boolean>): List<DownloadJob> =
        JobsTable
            .selectAll()
            .where { condition() }
            .orderBy(JobsTable.id to SortOrder.ASC)
            .map(::downloadJob)

    /** The cleanup rows of [jobs]; any still incomplete keeps the work from being removed. */
    private fun availableCleanup(jobs: List<DownloadJob>): List<Int> {
        val cleanup =
            jobs.map { it.id }.chunked(500).flatMap { ids ->
                SourceJobCleanupTable.selectAll().where { SourceJobCleanupTable.jobId inList ids }.toList()
            }
        if (cleanup.any { it[SourceJobCleanupTable.complete] == 0 }) throw QueueFailure("LIBRARY_REMOVAL_PENDING")
        return cleanup.map { it[SourceJobCleanupTable.id] }
    }

    private class Work(
        val identities: List<MangaIdentity>,
        val keys: Set<String>,
        val jobs: List<DownloadJob>,
    )
}

private const val WORK_REMOVED = "WORK_REMOVED"
