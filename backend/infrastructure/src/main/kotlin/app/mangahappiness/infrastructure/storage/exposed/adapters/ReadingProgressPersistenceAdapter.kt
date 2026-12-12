package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.models.ProgressSave
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.services.ReadingProgressBusinessService
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterProgressTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Chapter progress of each user. The revision check and the write share one short write
 * transaction, so of two saves based on the same revision exactly one applies.
 *
 * In a library work the read state belongs to the chapter key: a mark or a completion is
 * written to every row the user has for the key, and the progress of a version is its own row or,
 * when a later mark was made on another version, that mark. A partial position stays in the row of
 * the version it was saved in. Outside the library, progress is per identity.
 */
internal class ReadingProgressPersistenceAdapter(
    private val db: BusinessDatabase,
    private val now: () -> Long = System::currentTimeMillis,
) : ReadingProgressStore {
    override fun work(
        userId: String,
        sourceId: String,
        mangaId: String,
    ): List<ChapterProgress> =
        db.read {
            val user = user(userId)
            val own =
                ChapterProgressTable
                    .selectAll()
                    .where {
                        (ChapterProgressTable.userId eq user) and (ChapterProgressTable.sourceId eq sourceId) and
                            (ChapterProgressTable.mangaId eq mangaId)
                    }.orderBy(ChapterProgressTable.id to SortOrder.ASC)
                    .toList()
            progressOf(user, MangaIdentity(sourceId, mangaId), own)
        }

    override fun works(
        userId: String,
        works: Set<MangaIdentity>,
    ): List<ChapterProgress> {
        if (works.isEmpty()) return emptyList()
        return db.read {
            val user = user(userId)
            val ids = works.map(MangaIdentity::mangaId).distinct()
            // Bound each query's parameter count for large SQLite libraries.
            val saved =
                ids
                    .chunked(CHUNK)
                    .flatMap { chunk ->
                        ChapterProgressTable
                            .selectAll()
                            .where { (ChapterProgressTable.userId eq user) and (ChapterProgressTable.mangaId inList chunk) }
                            .orderBy(ChapterProgressTable.id to SortOrder.ASC)
                            .toList()
                    }.groupBy { MangaIdentity(it[ChapterProgressTable.sourceId], it[ChapterProgressTable.mangaId]) }
            works.flatMap { progressOf(user, it, saved[it].orEmpty()) }
        }
    }

    override fun chapter(
        userId: String,
        chapter: ChapterIdentity,
    ): ChapterProgress? = db.read { effective(user(userId), chapter).progress }

    override fun save(
        userId: String,
        chapter: ChapterIdentity,
        change: ProgressChange,
        baseRevision: Long?,
        history: HistoryRecord?,
    ): ProgressSave =
        db.write {
            val user = user(userId)
            val resolved = effective(user, chapter)
            val current = resolved.progress
            if (baseRevision != null && (current?.revision ?: 0) != baseRevision) return@write ProgressSave(current, conflict = true)
            val applied = ReadingProgressBusinessService.applied(current, change)
            val saved = applied?.let { (state, position) -> progress(apply(resolved, user, chapter, state, position)) } ?: current
            val acceptedReading =
                when (change) {
                    is ProgressChange.Position -> saved?.state == ReadingState.READING && saved.position == change.position
                    ProgressChange.Complete -> applied != null
                    is ProgressChange.Mark -> false
                }
            val recorded = acceptedReading && history?.chapter == chapter && ReadingHistoryPersistenceAdapter.recordReading(user, history)
            ProgressSave(saved, changed = applied != null, historyChanged = recorded)
        }

    override fun markRead(
        userId: String,
        chapters: Collection<ChapterIdentity>,
    ): List<ChapterProgress> =
        db.write {
            val user = user(userId)
            chapters.distinct().mapNotNull { chapter ->
                val resolved = effective(user, chapter)
                if (resolved.progress?.read == true) null else progress(apply(resolved, user, chapter, ReadingState.READ, null))
            }
        }

    override fun markUnread(
        userId: String,
        chapters: Collection<ChapterIdentity>,
    ): List<ChapterProgress> =
        db.write {
            val user = user(userId)
            chapters.distinct().mapNotNull { chapter ->
                val resolved = effective(user, chapter)
                if (resolved.progress?.read != true) return@mapNotNull null
                progress(apply(resolved, user, chapter, ReadingState.UNREAD, null))
            }
        }

    override fun carryRead(equivalents: Map<ChapterIdentity, ChapterIdentity>): Int =
        db.write {
            var created = 0
            for ((from, to) in equivalents) {
                val readers =
                    ChapterProgressTable
                        .selectAll()
                        .where {
                            (ChapterProgressTable.sourceId eq from.sourceId) and (ChapterProgressTable.mangaId eq from.mangaId) and
                                (ChapterProgressTable.chapterId eq from.chapterId) and (ChapterProgressTable.state eq READ)
                        }.orderBy(ChapterProgressTable.id to SortOrder.ASC)
                        .toList()
                for (reader in readers) {
                    val readerId = reader[ChapterProgressTable.userId]
                    if (find(readerId, to) != null) continue
                    write(null, readerId, to, ReadingState.READ, null, ChapterKeyLookup.key(to))
                    created++
                }
            }
            created
        }

    /** The rows a version's progress is decided from: its own and the other rows of its chapter key. */
    private class Resolved(
        val own: ResultRow?,
        val key: String?,
        val others: List<ResultRow>,
        val progress: ChapterProgress?,
    )

    private fun effective(
        user: Int,
        chapter: ChapterIdentity,
    ): Resolved {
        val own = find(user, chapter)
        val lineage = ChapterKeyLookup.lineage(chapter) ?: return Resolved(own, null, emptyList(), own?.let(::progress))
        val ownId = own?.get(ChapterProgressTable.id)
        val others =
            (byKeys(user, listOf(lineage.key)) + lineage.versions.mapNotNull { find(user, it) })
                .distinctBy { it[ChapterProgressTable.id] }
                .filter { it[ChapterProgressTable.id] != ownId }
        val progress = ReadingProgressBusinessService.effective(chapter, own?.let(::progress), others.map(::progress))
        return Resolved(own, lineage.key, others, progress)
    }

    /**
     * Writes [state] to the version's own row; a read or unread state also goes to every other row
     * of its chapter key, which loses its position.
     */
    private fun apply(
        resolved: Resolved,
        user: Int,
        chapter: ChapterIdentity,
        state: ReadingState,
        position: ReadingPosition?,
    ): ResultRow {
        val written = write(resolved.own, user, chapter, state, position, resolved.key)
        if (state != ReadingState.READING) {
            for (row in resolved.others) {
                if (row[ChapterProgressTable.state] == state.wire) continue
                write(
                    row,
                    user,
                    progress(row).chapter,
                    state,
                    null,
                    row[ChapterProgressTable.chapterKey] ?: resolved.key,
                    written[ChapterProgressTable.updatedAt],
                )
            }
        }
        return written
    }

    /** The progress of every chapter of [work] the user has: each listed version by its key, then the rest. */
    private fun progressOf(
        user: Int,
        work: MangaIdentity,
        own: List<ResultRow>,
    ): List<ChapterProgress> {
        val versions = ChapterKeyLookup.work(work.sourceId, work.mangaId) ?: return own.map(::progress)
        if (versions.isEmpty()) return own.map(::progress)
        val all =
            (
                own +
                    versions.values
                        .distinct()
                        .chunked(CHUNK)
                        .flatMap { byKeys(user, it) }
            ).distinctBy { it[ChapterProgressTable.id] }
        val byIdentity = all.associateBy { progress(it).chapter }
        val keyOf = { row: ResultRow ->
            versions[progress(row).chapter] ?: row[ChapterProgressTable.chapterKey]?.takeIf { it in versions.values }
        }
        val byKey = all.groupBy(keyOf)
        val listed =
            versions.mapNotNull { (identity, key) ->
                val mine = byIdentity[identity]
                val mineId = mine?.get(ChapterProgressTable.id)
                val others = byKey[key].orEmpty().filter { it[ChapterProgressTable.id] != mineId }.map(::progress)
                ReadingProgressBusinessService.effective(identity, mine?.let(::progress), others)
            }
        return listed + own.filter { progress(it).chapter !in versions }.map(::progress)
    }

    private fun write(
        existing: ResultRow?,
        user: Int,
        chapter: ChapterIdentity,
        state: ReadingState,
        position: ReadingPosition?,
        key: String?,
        at: Long = now(),
    ): ResultRow {
        val id =
            if (existing == null) {
                ChapterProgressTable.insert {
                    it[userId] = user
                    it[sourceId] = chapter.sourceId
                    it[mangaId] = chapter.mangaId
                    it[chapterId] = chapter.chapterId
                    it[ChapterProgressTable.state] = state.wire
                    it[sourcePage] = position?.sourcePage
                    it[part] = position?.part
                    it[imageIndex] = position?.imageIndex
                    it[revision] = 1L
                    it[updatedAt] = at
                    it[chapterKey] = key
                } get ChapterProgressTable.id
            } else {
                val rowId = existing[ChapterProgressTable.id]
                val chapterKey = existing[ChapterProgressTable.chapterKey] ?: key
                ChapterProgressTable.update({ ChapterProgressTable.id eq rowId }) {
                    it[ChapterProgressTable.state] = state.wire
                    it[sourcePage] = position?.sourcePage
                    it[part] = position?.part
                    it[imageIndex] = position?.imageIndex
                    it[revision] = existing[ChapterProgressTable.revision] + 1
                    it[updatedAt] = at
                    it[ChapterProgressTable.chapterKey] = chapterKey
                }
                rowId
            }
        return ChapterProgressTable.selectAll().where { ChapterProgressTable.id eq id }.single()
    }

    private fun byKeys(
        user: Int,
        keys: Collection<String>,
    ): List<ResultRow> =
        ChapterProgressTable
            .selectAll()
            .where { (ChapterProgressTable.userId eq user) and (ChapterProgressTable.chapterKey inList keys) }
            .orderBy(ChapterProgressTable.id to SortOrder.ASC)
            .toList()

    private fun find(
        user: Int,
        chapter: ChapterIdentity,
    ): ResultRow? =
        ChapterProgressTable
            .selectAll()
            .where {
                (ChapterProgressTable.userId eq user) and (ChapterProgressTable.sourceId eq chapter.sourceId) and
                    (ChapterProgressTable.mangaId eq chapter.mangaId) and (ChapterProgressTable.chapterId eq chapter.chapterId)
            }.singleOrNull()

    private fun progress(row: ResultRow): ChapterProgress {
        val state = ReadingState.fromWire(row[ChapterProgressTable.state])
        val position =
            if (state == ReadingState.READING) {
                ReadingPosition(
                    checkNotNull(row[ChapterProgressTable.sourcePage]),
                    checkNotNull(row[ChapterProgressTable.part]),
                    checkNotNull(row[ChapterProgressTable.imageIndex]),
                )
            } else {
                null
            }
        return ChapterProgress(
            ChapterIdentity(row[ChapterProgressTable.sourceId], row[ChapterProgressTable.mangaId], row[ChapterProgressTable.chapterId]),
            state,
            position,
            row[ChapterProgressTable.revision],
            row[ChapterProgressTable.updatedAt],
        )
    }

    private fun user(publicId: String): Int =
        UsersTable
            .selectAll()
            .where { UsersTable.publicId eq publicId }
            .singleOrNull()
            ?.get(UsersTable.id) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)

    private companion object {
        val READ = ReadingState.READ.wire
        const val CHUNK = 500
    }
}
