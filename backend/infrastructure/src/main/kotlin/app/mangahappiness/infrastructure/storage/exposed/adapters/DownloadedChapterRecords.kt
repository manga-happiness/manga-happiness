package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.DownloadRegistration
import app.mangahappiness.domain.models.download.DownloadCandidate
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.services.ChapterKeyBusinessService
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadCandidatesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.OutputRemovalsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.notExists
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

/**
 * Downloaded chapters read and written inside the caller's transaction, so a job completion, an
 * import, a library admission or a chapter list change records them atomically with its own
 * change. Keys and numbers are always effective: the ones the work's durable list gives the chapter.
 */
internal object DownloadedChapterRecords {
    fun row(id: String): ResultRow? = DownloadedChaptersTable.selectAll().where { DownloadedChaptersTable.downloadId eq id }.singleOrNull()

    fun downloaded(id: String): DownloadedChapter? = row(id)?.let(::domain)

    /**
     * Registers [chapter] in its place, replacing the downloaded chapters there under another id and
     * recording their outputs for removal (`REPLACED`). The library link is the chapter's when its work
     * still exists, else the work bound to its source work; the key and the number are the ones that
     * work's list gives it.
     */
    fun register(
        chapter: DownloadedChapter,
        now: Long,
    ): DownloadRegistration {
        val libraryId = chapter.libraryId?.takeIf(::entryExists) ?: LibraryWorks.boundLibraryId(chapter.sourceId, chapter.mangaId)
        val recorded = chapter.copy(libraryId = libraryId, chapterKey = chapter.chapterKey.takeIf { libraryId != null })
        val registered = Listed.of(libraryId).align(recorded)
        return DownloadRegistration(registered, put(registered, now, REPLACED))
    }

    /**
     * Writes [chapter], already aligned with its work's list, in its place. Whatever else is there, by
     * number, key or identity, loses its record and has its output recorded for removal; returns it.
     */
    fun put(
        chapter: DownloadedChapter,
        now: Long,
        reason: String,
    ): List<DownloadedChapter> {
        val replaced = occupants(chapter).filter { it.id != chapter.id }
        for (previous in replaced) {
            DownloadedChaptersTable.deleteWhere { DownloadedChaptersTable.downloadId eq previous.id }
            enqueueRemoval(previous.relativePath, previous.id, reason, now)
        }
        val same = row(chapter.id)
        if (same == null) {
            DownloadedChaptersTable.insert { write(it, chapter) }
        } else {
            val previous = domain(same)
            if (previous.relativePath != chapter.relativePath) enqueueRemoval(previous.relativePath, previous.id, reason, now)
            DownloadedChaptersTable.update({ DownloadedChaptersTable.id eq same[DownloadedChaptersTable.id] }) { write(it, chapter) }
        }
        // Its work may have entered the library, or changed folders, while the output was being made.
        WorkFolderRecords.waitUnlessInPlace(chapter)
        return replaced
    }

    /** Records [relativePath] of [downloadId] for removal outside the transaction. */
    fun enqueueRemoval(
        relativePath: String,
        downloadId: String,
        reason: String,
        now: Long,
    ) {
        OutputRemovalsTable.insertIgnore {
            it[OutputRemovalsTable.relativePath] = relativePath
            it[OutputRemovalsTable.downloadId] = downloadId
            it[OutputRemovalsTable.reason] = reason
            it[createdAt] = now
        }
    }

    /**
     * Links the downloaded chapters of the source work [sourceId]/[mangaId] without a work to
     * [libraryId] and gives them their keys and numbers, as the admission of that work does.
     */
    fun link(
        libraryId: String,
        sourceId: String,
        mangaId: String,
    ): Boolean {
        val joining =
            DownloadedChaptersTable
                .selectAll()
                .where {
                    DownloadedChaptersTable.libraryId.isNull() and (DownloadedChaptersTable.sourceId eq sourceId) and
                        (DownloadedChaptersTable.mangaId eq mangaId)
                }.map(::domain)
        return align(libraryId, joining)
    }

    /**
     * Gives the downloaded chapters of [libraryId], and those [joining] it, the key and the number its
     * list now gives them. Of those that come to share a place only the most recent stays; the others
     * become candidates of that place, for the reconciliation to choose between them. Returns true
     * when it moved one.
     */
    fun align(
        libraryId: String,
        joining: List<DownloadedChapter> = emptyList(),
    ): Boolean {
        val stored =
            DownloadedChaptersTable
                .selectAll()
                .where { DownloadedChaptersTable.libraryId eq libraryId }
                .map(::domain) + joining
        if (stored.isEmpty()) return false
        val listed = Listed.of(libraryId)
        // A key of an earlier list no chapter took over still names its chapter in the public ids.
        val wanted =
            stored.map { chapter ->
                val aligned = listed.align(chapter.copy(libraryId = libraryId))
                chapter to if (aligned.chapterKey == null) aligned.copy(chapterKey = chapter.chapterKey) else aligned
            }
        val newest =
            compareByDescending<Pair<DownloadedChapter, DownloadedChapter>> {
                it.second.createdAt
            }.thenByDescending { it.second.id }
        val groups = wanted.groupBy { DownloadedChapterBusinessService.place(it.second) }.values.map { it.sortedWith(newest) }
        val candidates = groups.flatMap { it.drop(1) }.map { it.second }
        for (chapter in candidates) {
            DownloadedChaptersTable.deleteWhere { DownloadedChaptersTable.downloadId eq chapter.id }
            insertCandidate(asCandidate(chapter))
        }
        val changed = groups.map { it.first() }.filter { (before, after) -> before != after }
        // Two chapters may exchange their numbers or keys: every changed one lets go of its own first.
        for ((before, _) in changed) {
            DownloadedChaptersTable.update({ DownloadedChaptersTable.downloadId eq before.id }) {
                it[DownloadedChaptersTable.libraryId] = libraryId
                it[chapterKey] = UUID.randomUUID().toString()
                it[chapterNumber] = null
            }
        }
        for ((_, after) in changed) {
            DownloadedChaptersTable.update({ DownloadedChaptersTable.downloadId eq after.id }) {
                it[chapterKey] = after.chapterKey
                it[chapterNumber] = after.chapterNumber
            }
        }
        return candidates.isNotEmpty()
    }

    /** The chapter keys of [libraryId] with a downloaded chapter. */
    fun keys(libraryId: String): Set<String> =
        DownloadedChaptersTable
            .select(DownloadedChaptersTable.chapterKey)
            .where { (DownloadedChaptersTable.libraryId eq libraryId) and DownloadedChaptersTable.chapterKey.isNotNull() }
            .mapTo(mutableSetOf()) { checkNotNull(it[DownloadedChaptersTable.chapterKey]) }

    /** The library works with a downloaded chapter whose key their list no longer has. */
    fun unaligned(): List<String> {
        val chapters = ServerLibraryChaptersTable
        return DownloadedChaptersTable
            .select(DownloadedChaptersTable.libraryId)
            .where {
                DownloadedChaptersTable.chapterKey.isNotNull() and
                    notExists(
                        chapters.selectAll().where {
                            (chapters.libraryId eq DownloadedChaptersTable.libraryId) and
                                (chapters.chapterKey eq DownloadedChaptersTable.chapterKey)
                        },
                    )
            }.withDistinct()
            .mapNotNull { it[DownloadedChaptersTable.libraryId] }
    }

    /** The list of a library work as its downloads are aligned with it; empty outside the library. */
    class Listed private constructor(
        chapters: List<LibraryChapter>,
    ) {
        private val keys = ChapterKeyBusinessService.keys(chapters)
        private val numbered = DownloadedChapterBusinessService.numbered(chapters)

        fun align(chapter: DownloadedChapter): DownloadedChapter = DownloadedChapterBusinessService.aligned(chapter, keys, numbered)

        companion object {
            fun of(libraryId: String?): Listed = Listed(libraryId?.let { LibraryChapterRecords().load(it) }.orEmpty())
        }
    }

    fun insertCandidate(candidate: DownloadCandidate) {
        val chapter = candidate.chapter
        DownloadCandidatesTable.insert {
            it[downloadId] = chapter.id
            it[libraryId] = chapter.libraryId
            it[chapterKey] = chapter.chapterKey
            it[sourceId] = chapter.sourceId
            it[mangaId] = chapter.mangaId
            it[chapterId] = chapter.chapterId
            it[chapterNumber] = chapter.chapterNumber
            it[mangaTitle] = chapter.mangaTitle
            it[chapterName] = chapter.chapterName
            it[outputPath] = candidate.outputPath
            it[format] = chapter.format.name
            it[fileCount] = chapter.fileCount
            it[bytes] = chapter.bytes
            it[origin] = chapter.origin.name
            it[createdAt] = chapter.createdAt
            it[admittedAt] = candidate.admittedAt
            it[sequence] = candidate.sequence
        }
    }

    /**
     * Records for removal the copies still waiting to be compared that [belongs] picks: they go with the
     * downloaded chapter, or the work, whose place they wait for.
     */
    fun removeCandidates(
        now: Long,
        reason: String,
        belongs: (DownloadedChapter) -> Boolean,
    ) {
        for (candidate in DownloadCandidatesTable.selectAll().map(::candidate).filter { belongs(it.chapter) }) {
            DownloadCandidatesTable.deleteWhere { DownloadCandidatesTable.downloadId eq candidate.chapter.id }
            DownloadedChapterBusinessService.relativePath(candidate)?.let { enqueueRemoval(it, candidate.chapter.id, reason, now) }
        }
    }

    /** The downloaded chapters [chapter] would replace: by its number, its key or, without a key, its identity. */
    fun occupants(chapter: DownloadedChapter): List<DownloadedChapter> =
        occupied(chapter.libraryId, chapter.chapterKey, chapter.chapterNumber, chapter.identity)

    /** Whether a chapter of the library work [libraryId] already has a downloaded chapter, by any of what names it. */
    fun occupied(
        libraryId: String?,
        key: String?,
        number: String?,
        identity: ChapterIdentity,
    ): List<DownloadedChapter> {
        val table = DownloadedChaptersTable
        val source = (table.sourceId eq identity.sourceId) and (table.mangaId eq identity.mangaId)
        val conditions =
            listOfNotNull(
                number?.let {
                    (if (libraryId != null) table.libraryId eq libraryId else table.libraryId.isNull() and source) and
                        (table.chapterNumber eq it)
                },
                key?.let { (table.libraryId eq libraryId) and (table.chapterKey eq it) },
                (source and (table.chapterId eq identity.chapterId) and table.chapterKey.isNull()).takeIf { key == null },
            )
        return table.selectAll().where { conditions.reduce { a, b -> a or b } }.map(::domain)
    }

    /** The downloaded chapter in exactly the place of [chapter]. */
    fun occupant(chapter: DownloadedChapter): DownloadedChapter? {
        val place = DownloadedChapterBusinessService.place(chapter)
        return occupants(chapter).firstOrNull { DownloadedChapterBusinessService.place(it) == place }
    }

    private fun entryExists(libraryId: String): Boolean =
        ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq libraryId }.any()

    fun domain(row: ResultRow): DownloadedChapter =
        DownloadedChapter(
            row[DownloadedChaptersTable.downloadId],
            row[DownloadedChaptersTable.libraryId],
            row[DownloadedChaptersTable.chapterKey],
            row[DownloadedChaptersTable.sourceId],
            row[DownloadedChaptersTable.mangaId],
            row[DownloadedChaptersTable.chapterId],
            row[DownloadedChaptersTable.chapterNumber],
            row[DownloadedChaptersTable.mangaTitle],
            row[DownloadedChaptersTable.chapterName],
            row[DownloadedChaptersTable.relativePath],
            OutputFormat.valueOf(row[DownloadedChaptersTable.format]),
            row[DownloadedChaptersTable.fileCount],
            row[DownloadedChaptersTable.bytes],
            DownloadOrigin.valueOf(row[DownloadedChaptersTable.origin]),
            row[DownloadedChaptersTable.createdAt],
        )

    fun candidate(row: ResultRow): DownloadCandidate =
        DownloadCandidate(
            DownloadedChapter(
                row[DownloadCandidatesTable.downloadId],
                row[DownloadCandidatesTable.libraryId],
                row[DownloadCandidatesTable.chapterKey],
                row[DownloadCandidatesTable.sourceId],
                row[DownloadCandidatesTable.mangaId],
                row[DownloadCandidatesTable.chapterId],
                row[DownloadCandidatesTable.chapterNumber],
                row[DownloadCandidatesTable.mangaTitle],
                row[DownloadCandidatesTable.chapterName],
                "",
                OutputFormat.valueOf(row[DownloadCandidatesTable.format]),
                row[DownloadCandidatesTable.fileCount],
                row[DownloadCandidatesTable.bytes],
                DownloadOrigin.valueOf(row[DownloadCandidatesTable.origin]),
                row[DownloadCandidatesTable.createdAt],
            ),
            row[DownloadCandidatesTable.outputPath],
            row[DownloadCandidatesTable.admittedAt],
            row[DownloadCandidatesTable.sequence],
        )

    /** A downloaded chapter as a candidate of its own place, with its relative path as the output path. */
    fun asCandidate(chapter: DownloadedChapter): DownloadCandidate = DownloadCandidate(chapter, chapter.relativePath, chapter.createdAt, 0)

    fun write(
        statement: UpdateBuilder<*>,
        chapter: DownloadedChapter,
    ) {
        require(chapter.relativePath.isNotEmpty()) { "A downloaded chapter needs its output path" }
        statement[DownloadedChaptersTable.downloadId] = chapter.id
        statement[DownloadedChaptersTable.libraryId] = chapter.libraryId
        statement[DownloadedChaptersTable.chapterKey] = chapter.chapterKey
        statement[DownloadedChaptersTable.sourceId] = chapter.sourceId
        statement[DownloadedChaptersTable.mangaId] = chapter.mangaId
        statement[DownloadedChaptersTable.chapterId] = chapter.chapterId
        statement[DownloadedChaptersTable.chapterNumber] = chapter.chapterNumber
        statement[DownloadedChaptersTable.mangaTitle] = chapter.mangaTitle
        statement[DownloadedChaptersTable.chapterName] = chapter.chapterName
        statement[DownloadedChaptersTable.relativePath] = chapter.relativePath
        statement[DownloadedChaptersTable.format] = chapter.format.name
        statement[DownloadedChaptersTable.fileCount] = chapter.fileCount
        statement[DownloadedChaptersTable.bytes] = chapter.bytes
        statement[DownloadedChaptersTable.origin] = chapter.origin.name
        statement[DownloadedChaptersTable.createdAt] = chapter.createdAt
    }

    const val REPLACED = "REPLACED"
    const val DUPLICATE = "DUPLICATE"
}
