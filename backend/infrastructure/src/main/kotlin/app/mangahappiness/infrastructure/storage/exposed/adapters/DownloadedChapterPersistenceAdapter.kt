package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.DownloadCandidateGroup
import app.mangahappiness.application.models.DownloadRegistration
import app.mangahappiness.application.models.DownloadedWorks
import app.mangahappiness.application.stores.DownloadCandidateStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.OutputRemovalStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.download.OutputRemoval
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadCandidatesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.OutputRemovalsTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Downloaded chapters, their pending output removals and the candidates of the reconciliation. Every
 * change of a downloaded chapter appends a queue event, so open screens refresh what they show.
 */
internal class DownloadedChapterPersistenceAdapter(
    private val db: BusinessDatabase,
    private val events: QueueEventWriter,
    private val now: () -> Long,
    private val folderEvents: WorkFolderEvents = WorkFolderEvents(db),
) : DownloadedChapterStore,
    OutputRemovalStore,
    DownloadCandidateStore {
    private val chapters = LibraryChapterRecords()

    override fun downloaded(id: String): DownloadedChapter? = db.read { DownloadedChapterRecords.downloaded(id) }

    override fun all(): List<DownloadedChapter> =
        db.read {
            DownloadedChaptersTable
                .selectAll()
                .orderBy(DownloadedChaptersTable.createdAt to SortOrder.DESC, DownloadedChaptersTable.downloadId to SortOrder.DESC)
                .map(DownloadedChapterRecords::domain)
        }

    override fun linkedOrUnlinked(libraryId: String): List<DownloadedChapter> =
        db.read {
            DownloadedChaptersTable
                .selectAll()
                .where { (DownloadedChaptersTable.libraryId eq libraryId) or DownloadedChaptersTable.libraryId.isNull() }
                .orderBy(DownloadedChaptersTable.createdAt to SortOrder.DESC, DownloadedChaptersTable.downloadId to SortOrder.DESC)
                .map(DownloadedChapterRecords::domain)
        }

    override fun ofWork(
        libraryId: String?,
        sourceId: String?,
        mangaId: String?,
    ): List<DownloadedChapter> =
        db.read {
            if (libraryId == null && (sourceId == null || mangaId == null)) return@read emptyList()
            DownloadedChaptersTable
                .selectAll()
                .where {
                    val linked = libraryId?.let { DownloadedChaptersTable.libraryId eq it }
                    val unlinked =
                        if (sourceId != null && mangaId != null) {
                            DownloadedChaptersTable.libraryId.isNull() and (DownloadedChaptersTable.sourceId eq sourceId) and
                                (DownloadedChaptersTable.mangaId eq mangaId)
                        } else {
                            null
                        }
                    listOfNotNull(linked, unlinked).reduce { a, b -> a or b }
                }.orderBy(DownloadedChaptersTable.createdAt to SortOrder.DESC, DownloadedChaptersTable.downloadId to SortOrder.DESC)
                .map(DownloadedChapterRecords::domain)
        }

    // Both read the `downloaded_chapters_library` index: the first without the table.
    override fun downloadedWorks(): DownloadedWorks =
        db.read {
            val table = DownloadedChaptersTable
            val linked =
                table
                    .select(table.libraryId)
                    .where { table.libraryId.isNotNull() }
                    .withDistinct()
                    .mapNotNullTo(mutableSetOf()) { it[table.libraryId] }
            val unlinked =
                table
                    .select(table.sourceId, table.mangaId)
                    .where { table.libraryId.isNull() }
                    .withDistinct()
                    .mapTo(mutableSetOf()) { MangaIdentity(it[table.sourceId], it[table.mangaId]) }
            DownloadedWorks(linked, unlinked)
        }

    override fun present(ids: Collection<String>): Set<String> =
        if (ids.isEmpty()) {
            emptySet()
        } else {
            db.read {
                ids.distinct().chunked(500).flatMapTo(mutableSetOf()) { chunk ->
                    DownloadedChaptersTable
                        .select(DownloadedChaptersTable.downloadId)
                        .where { DownloadedChaptersTable.downloadId inList chunk }
                        .map { it[DownloadedChaptersTable.downloadId] }
                }
            }
        }

    override fun register(
        chapter: DownloadedChapter,
        local: LibraryChapter?,
    ): DownloadRegistration =
        db.write {
            if (local != null) chapters.addLocal(checkNotNull(chapter.libraryId) { "A local chapter belongs to a work" }, local)
            DownloadedChapterRecords.register(chapter, now()).also { events.append(DOWNLOADED, chapter.id) }
        }

    override fun delete(
        id: String,
        relativePath: String,
    ): Boolean =
        db.write {
            val chapter = DownloadedChapterRecords.downloaded(id)
            val deleted =
                DownloadedChaptersTable.deleteWhere {
                    (DownloadedChaptersTable.downloadId eq id) and (DownloadedChaptersTable.relativePath eq relativePath)
                } == 1
            if (deleted) {
                val libraryId = chapter?.libraryId
                val key = chapter?.chapterKey
                // A local chapter has no other copy; without its download it leaves the work's list.
                if (libraryId != null && key != null) chapters.removeLocal(libraryId, key)
                chapter?.let(::removeCopies)
                events.append(DOWNLOADED, id)
            }
            deleted
        }

    override fun discard(
        id: String,
        reason: String,
    ): Boolean =
        db.write {
            val chapter = DownloadedChapterRecords.downloaded(id) ?: return@write false
            DownloadedChaptersTable.deleteWhere { DownloadedChaptersTable.downloadId eq id }
            DownloadedChapterRecords.enqueueRemoval(chapter.relativePath, chapter.id, reason, now())
            removeCopies(chapter)
            events.append(DOWNLOADED, id)
            true
        }

    /** The older copies of a deleted chapter go too, or the choice between them would bring it back. */
    private fun removeCopies(chapter: DownloadedChapter) {
        val place = DownloadedChapterBusinessService.place(chapter)
        DownloadedChapterRecords.removeCandidates(now(), DownloadedChapterRecords.DUPLICATE) {
            DownloadedChapterBusinessService.place(it) == place
        }
    }

    override fun measured(
        id: String,
        bytes: Long,
    ) {
        db.write {
            DownloadedChaptersTable.update(
                { DownloadedChaptersTable.downloadId eq id },
            ) { it[DownloadedChaptersTable.bytes] = bytes }
        }
    }

    override fun moved(
        id: String,
        fromPath: String,
        toPath: String,
    ): Boolean =
        db.write {
            DownloadedChaptersTable.update({
                (DownloadedChaptersTable.downloadId eq id) and (DownloadedChaptersTable.relativePath eq fromPath)
            }) { it[relativePath] = toPath } == 1
        }

    override fun retitled(
        id: String,
        relativePath: String,
        series: String,
        bytes: Long,
    ): Boolean =
        db.write {
            DownloadedChaptersTable.update({
                (DownloadedChaptersTable.downloadId eq id) and (DownloadedChaptersTable.relativePath eq relativePath)
            }) {
                it[mangaTitle] = series
                it[DownloadedChaptersTable.bytes] = bytes
            } == 1
        }

    override fun relocated(
        id: String,
        fromPath: String,
        toPath: String,
        format: OutputFormat,
        bytes: Long,
    ): Boolean =
        db.write {
            val previous = if (format == OutputFormat.CBZ) OutputFormat.FOLDER else OutputFormat.CBZ
            // relative_path is unique: a path another downloaded chapter records is refused here, before the
            // index would refuse it. Write transactions are serialized, so nothing takes it in between.
            val taken =
                DownloadedChaptersTable
                    .select(DownloadedChaptersTable.id)
                    .where { DownloadedChaptersTable.relativePath eq toPath }
                    .limit(1)
                    .any()
            if (taken) return@write false
            val moved =
                DownloadedChaptersTable.update({
                    (DownloadedChaptersTable.downloadId eq id) and (DownloadedChaptersTable.relativePath eq fromPath) and
                        (DownloadedChaptersTable.format eq previous.name)
                }) {
                    it[DownloadedChaptersTable.relativePath] = toPath
                    it[DownloadedChaptersTable.format] = format.name
                    it[DownloadedChaptersTable.bytes] = bytes
                } == 1
            if (moved) events.append(DOWNLOADED, id)
            moved
        }

    override fun removals(): List<OutputRemoval> =
        db.read {
            OutputRemovalsTable.selectAll().orderBy(OutputRemovalsTable.id to SortOrder.ASC).map {
                OutputRemoval(
                    it[OutputRemovalsTable.id],
                    it[OutputRemovalsTable.relativePath],
                    it[OutputRemovalsTable.downloadId],
                    it[OutputRemovalsTable.reason],
                    it[OutputRemovalsTable.createdAt],
                )
            }
        }

    override fun finish(removal: OutputRemoval) {
        // A removal whose folder was renamed meanwhile stays, to be tried at the path it has now.
        db.write {
            OutputRemovalsTable.deleteWhere {
                (OutputRemovalsTable.id eq removal.id) and (OutputRemovalsTable.relativePath eq removal.relativePath)
            }
        }
    }

    override fun hasCandidates(): Boolean = db.read { DownloadCandidatesTable.selectAll().limit(1).any() }

    override fun groups(): List<DownloadCandidateGroup> =
        db.read {
            val lists = HashMap<String?, DownloadedChapterRecords.Listed>()
            val candidates =
                DownloadCandidatesTable.selectAll().map(DownloadedChapterRecords::candidate).map { candidate ->
                    val chapter = candidate.chapter
                    val aligned = lists.getOrPut(chapter.libraryId) { DownloadedChapterRecords.Listed.of(chapter.libraryId) }.align(chapter)
                    candidate.copy(chapter = aligned.copy(chapterKey = aligned.chapterKey ?: chapter.chapterKey))
                }
            DownloadedChapterBusinessService.groups(candidates).map { group ->
                val current = DownloadedChapterRecords.occupant(group.first().chapter)
                val all = if (current == null) group else group + DownloadedChapterRecords.asCandidate(current)
                DownloadCandidateGroup(current, all.sortedWith(DownloadedChapterBusinessService.NEWEST_FIRST))
            }
        }

    override fun settle(
        settled: List<String>,
        current: DownloadedChapter?,
        chosen: DownloadedChapter,
        removed: List<DownloadedChapter>,
    ): Boolean =
        db.write {
            if (DownloadedChapterRecords.occupant(chosen)?.id != current?.id) return@write false
            settled.chunked(500).forEach { chunk ->
                DownloadCandidatesTable.deleteWhere { DownloadCandidatesTable.downloadId inList chunk }
            }
            val time = now()
            if (current?.id != chosen.id) DownloadedChapterRecords.put(chosen, time, DownloadedChapterRecords.DUPLICATE)
            removed.forEach { DownloadedChapterRecords.enqueueRemoval(it.relativePath, it.id, DownloadedChapterRecords.DUPLICATE, time) }
            // The chosen copy may be in a folder of the previous layout.
            folderEvents.changed()
            events.append(DOWNLOADED, chosen.id)
            true
        }

    override fun drop(ids: Collection<String>) {
        db.write {
            ids.chunked(500).forEach { chunk ->
                DownloadCandidatesTable.deleteWhere { DownloadCandidatesTable.downloadId inList chunk }
            }
        }
    }

    private companion object {
        const val DOWNLOADED = "downloaded"
    }
}
