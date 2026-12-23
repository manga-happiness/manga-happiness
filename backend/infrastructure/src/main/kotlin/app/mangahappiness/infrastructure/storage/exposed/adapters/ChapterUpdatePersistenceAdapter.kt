package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.ChapterUpdate
import app.mangahappiness.application.models.ChapterUpdatePosition
import app.mangahappiness.application.models.ChapterUpdateSlice
import app.mangahappiness.application.models.UpcomingRelease
import app.mangahappiness.application.models.UpdateDownloadState
import app.mangahappiness.application.stores.ChapterUpdateStore
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.progress.ChapterStatus
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.services.ChapterStatusBusinessService
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterProgressTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterUpdateItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.JobsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.booleanLiteral
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.exists
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.not
import org.jetbrains.exposed.v1.core.notExists
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.select
import java.time.LocalDate

internal class ChapterUpdatePersistenceAdapter(
    private val db: BusinessDatabase,
) : ChapterUpdateStore {
    private val items = ChapterUpdateItemsTable
    private val chapters = ServerLibraryChaptersTable
    private val works = ServerLibraryEntriesTable
    private val links = UserLibraryEntriesTable
    private val users = UsersTable
    private val progress = ChapterProgressTable
    private val downloads = DownloadedChaptersTable
    private val jobs = JobsTable
    private val ownProgress = progress.alias("current_progress")
    private val ownState = ownProgress[progress.state]
    private val ownDate = ownProgress[progress.updatedAt]

    override fun upcomingReleases(
        owner: String,
        from: LocalDate,
        until: LocalDate,
        hideNsfw: Boolean,
    ): List<UpcomingRelease> =
        db.read {
            users
                .join(links, JoinType.INNER, users.id, links.userId)
                .join(works, JoinType.INNER, links.libraryId, works.libraryId)
                .join(SourceInstallationsTable, JoinType.LEFT, works.sourceId, SourceInstallationsTable.sourceId)
                .select(works.libraryId, works.sourceId, works.title, works.snapshotJson, works.predictedReleaseDate)
                .where {
                    (users.publicId eq owner) and works.sourceId.isNotNull() and works.mangaId.isNotNull() and
                        (works.removalPending eq false) and (works.predictedReleaseDate greaterEq from.toString()) and
                        (works.predictedReleaseDate less until.toString()) and
                        (if (hideNsfw) effectiveWorkNsfw eq booleanLiteral(false) else Op.TRUE)
                }.orderBy(works.predictedReleaseDate to SortOrder.ASC, works.libraryId to SortOrder.ASC)
                .mapNotNull { row ->
                    val manga = CatalogJson.details(row[works.snapshotJson]).manga
                    if (manga.status == "ongoing") {
                        UpcomingRelease(
                            row[works.libraryId],
                            checkNotNull(row[works.sourceId]),
                            row[works.title],
                            LocalDate.parse(checkNotNull(row[works.predictedReleaseDate])),
                        )
                    } else {
                        null
                    }
                }
        }

    override fun page(
        owner: String,
        after: ChapterUpdatePosition?,
        limit: Int,
        statuses: Set<ChapterStatus>,
    ): ChapterUpdateSlice =
        db.read {
            val downloaded =
                exists(
                    downloads.select(downloads.id).where {
                        (downloads.libraryId eq items.libraryId) and (downloads.chapterKey eq items.chapterKey)
                    },
                )
            val queued =
                exists(
                    jobs.select(jobs.id).where {
                        (jobs.libraryId eq items.libraryId) and (jobs.chapterKey eq items.chapterKey) and (jobs.status inList activeJobs)
                    },
                )
            val newerMarks =
                progress.select(progress.id).where {
                    (progress.userId eq links.userId) and (progress.chapterKey eq items.chapterKey) and
                        (progress.state neq ReadingState.READING.wire) and (ownDate less progress.updatedAt)
                }
            val started = ownState.isNotNull() and (ownState eq ReadingState.READING.wire) and notExists(newerMarks)
            val completed =
                (ownState.isNotNull() and (ownState eq ReadingState.READ.wire) and notExists(newerMarks)) or latestReadMark()
            val isDownloaded = downloaded.alias("is_downloaded")
            val isQueued = queued.alias("is_queued")
            val isStarted = started.alias("is_started")
            val isCompleted = completed.alias("is_completed")
            val rows =
                users
                    .join(links, JoinType.INNER, users.id, links.userId)
                    .join(works, JoinType.INNER, links.libraryId, works.libraryId)
                    .join(items, JoinType.INNER, works.libraryId, items.libraryId)
                    .join(chapters, JoinType.INNER, additionalConstraint = {
                        (chapters.libraryId eq items.libraryId) and (chapters.chapterId eq items.chapterId) and
                            (chapters.chapterKey eq items.chapterKey)
                    })
                    .join(ownProgress, JoinType.LEFT, additionalConstraint = {
                        (ownProgress[progress.userId] eq links.userId) and (ownProgress[progress.sourceId] eq works.sourceId) and
                            (ownProgress[progress.mangaId] eq works.mangaId) and (ownProgress[progress.chapterId] eq items.chapterId)
                    })
                    .select(
                        items.libraryId,
                        works.title,
                        works.snapshotJson,
                        works.sourceId,
                        works.mangaId,
                        works.bindingRevision,
                        items.chapterKey,
                        items.chapterId,
                        chapters.chapterJson,
                        chapters.availableAtSource,
                        items.recordedAt,
                        items.id,
                        isDownloaded,
                        isQueued,
                        isStarted,
                        isCompleted,
                    ).where {
                        val availableStatuses =
                            mapOf(
                                ChapterStatus.DOWNLOADED to downloaded,
                                ChapterStatus.UNREAD to not(completed),
                                ChapterStatus.STARTED to started,
                                ChapterStatus.COMPLETED to completed,
                            )
                        (users.publicId eq owner) and before(after) and
                            (statuses.map(availableStatuses::getValue).reduceOrNull { left, right -> left or right } ?: Op.TRUE)
                    }.orderBy(items.recordedAt to SortOrder.DESC, items.id to SortOrder.DESC)
                    .limit(limit + 1)
                    .toList()
            val page = rows.take(limit)
            ChapterUpdateSlice(
                page.map { row ->
                    val hasDownload = row[isDownloaded]
                    val manga = CatalogJson.details(row[works.snapshotJson]).manga
                    val chapter = CatalogJson.chapter(row[chapters.chapterJson])
                    val bound = row[works.sourceId] == chapter.reference.sourceId && row[works.mangaId] == chapter.mangaId
                    val readingState =
                        when {
                            row[isCompleted] -> ReadingState.READ
                            row[isStarted] -> ReadingState.READING
                            else -> null
                        }
                    ChapterUpdate(
                        libraryId = row[items.libraryId],
                        workTitle = row[works.title],
                        sourceId = chapter.reference.sourceId,
                        mangaId = chapter.mangaId,
                        bindingRevision = row[works.bindingRevision].takeIf { bound },
                        availableAtSource = bound && row[chapters.availableAtSource] == 1,
                        chapterKey = row[items.chapterKey],
                        chapterId = row[items.chapterId],
                        chapterName = chapter.name,
                        discoveredAt = row[items.recordedAt],
                        downloadState =
                            when {
                                hasDownload -> UpdateDownloadState.DOWNLOADED
                                row[isQueued] -> UpdateDownloadState.QUEUED
                                else -> UpdateDownloadState.NOT_DOWNLOADED
                            },
                        statuses = ChapterStatusBusinessService.statuses(readingState, hasDownload),
                    )
                },
                if (rows.size > limit) page.last().position() else null,
            )
        }

    /** Like the reading progress adapter, only read/unread marks follow the key to another version. */
    private fun latestReadMark(): Op<Boolean> {
        val mark = progress.alias("read_mark")
        val markDate = mark[progress.updatedAt]
        return exists(
            mark.select(mark[progress.id]).where {
                (mark[progress.userId] eq links.userId) and (mark[progress.chapterKey] eq items.chapterKey) and
                    (mark[progress.state] eq ReadingState.READ.wire) and (ownDate.isNull() or (ownDate less markDate)) and
                    notExists(
                        progress.select(progress.id).where {
                            (progress.userId eq links.userId) and (progress.chapterKey eq items.chapterKey) and
                                (progress.state neq ReadingState.READING.wire) and
                                (
                                    (markDate less progress.updatedAt) or
                                        ((markDate eq progress.updatedAt) and (progress.id less mark[progress.id]))
                                )
                        },
                    )
            },
        )
    }

    private fun before(position: ChapterUpdatePosition?): Op<Boolean> {
        if (position == null) return Op.TRUE
        return (items.recordedAt less position.discoveredAt) or
            ((items.recordedAt eq position.discoveredAt) and (items.id less position.itemId))
    }

    private fun ResultRow.position() = ChapterUpdatePosition(this[items.recordedAt], this[items.id])

    private companion object {
        val activeJobs = JobStatus.entries.filterNot { it.terminal }.map { it.name }
    }
}
