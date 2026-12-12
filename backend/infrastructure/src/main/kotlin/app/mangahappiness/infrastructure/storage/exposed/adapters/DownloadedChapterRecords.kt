package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.DownloadRegistration
import app.mangahappiness.domain.models.download.DownloadCandidate
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadCandidatesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.OutputRemovalsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Downloaded chapters read and written inside the caller's transaction, so a job completion, an
 * import, a library admission or a chapter list change records them atomically with its own
 * change. Keys are always effective: the key the work's durable list gives the chapter.
 */
internal object DownloadedChapterRecords {
    fun row(id: String): ResultRow? = DownloadedChaptersTable.selectAll().where { DownloadedChaptersTable.downloadId eq id }.singleOrNull()

    fun downloaded(id: String): DownloadedChapter? = row(id)?.let(::domain)

    /**
     * Registers [chapter] in its place, replacing the downloaded chapter there under another id and
     * recording its output for removal (`REPLACED`). The library link is the chapter's when its work
     * still exists, else the work bound to its source work; the key is recomputed from that work's list.
     */
    fun register(
        chapter: DownloadedChapter,
        now: Long,
    ): DownloadRegistration {
        val libraryId = chapter.libraryId?.takeIf(::entryExists) ?: LibraryWorks.boundLibraryId(chapter.sourceId, chapter.mangaId)
        val key = libraryId?.let { effectiveKey(it, chapter.chapterKey, chapter.identity) }
        val registered = chapter.copy(libraryId = libraryId, chapterKey = key)
        val replaced = occupant(registered)?.let(::domain)?.takeIf { it.id != registered.id }
        if (replaced != null) {
            DownloadedChaptersTable.deleteWhere { DownloadedChaptersTable.downloadId eq replaced.id }
            enqueueRemoval(replaced.relativePath, replaced.id, REPLACED, now)
        }
        val same = row(registered.id)
        if (same == null) {
            DownloadedChaptersTable.insert { write(it, registered) }
        } else {
            val previous = domain(same)
            if (previous.relativePath != registered.relativePath) enqueueRemoval(previous.relativePath, previous.id, REPLACED, now)
            DownloadedChaptersTable.update({ DownloadedChaptersTable.id eq same[DownloadedChaptersTable.id] }) { write(it, registered) }
        }
        return DownloadRegistration(registered, replaced)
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
     * [libraryId] and gives them their keys, as the admission of that work does.
     */
    fun link(
        libraryId: String,
        sourceId: String,
        mangaId: String,
    ): Boolean {
        DownloadedChaptersTable.update({
            DownloadedChaptersTable.libraryId.isNull() and (DownloadedChaptersTable.sourceId eq sourceId) and
                (DownloadedChaptersTable.mangaId eq mangaId)
        }) { it[DownloadedChaptersTable.libraryId] = libraryId }
        return key(libraryId)
    }

    /**
     * Gives the downloaded chapters of [libraryId] without a key the key its list now gives their
     * identity. One whose key already belongs to another downloaded chapter of the work leaves its
     * place for the candidates of that key, for the reconciliation to choose between them. Returns
     * true when it moved one.
     */
    fun key(libraryId: String): Boolean {
        val listed = listedKeys(libraryId)
        if (listed.isEmpty()) return false
        var conflicts = false
        val unkeyed =
            DownloadedChaptersTable
                .selectAll()
                .where { (DownloadedChaptersTable.libraryId eq libraryId) and DownloadedChaptersTable.chapterKey.isNull() }
                .map(::domain)
        for (chapter in unkeyed) {
            val key = listed[chapter.identity] ?: continue
            val taken =
                DownloadedChaptersTable
                    .selectAll()
                    .where { (DownloadedChaptersTable.libraryId eq libraryId) and (DownloadedChaptersTable.chapterKey eq key) }
                    .any()
            if (!taken) {
                DownloadedChaptersTable.update({ DownloadedChaptersTable.downloadId eq chapter.id }) { it[chapterKey] = key }
                continue
            }
            DownloadedChaptersTable.deleteWhere { DownloadedChaptersTable.downloadId eq chapter.id }
            insertCandidate(DownloadCandidate(chapter.copy(chapterKey = key), chapter.relativePath, chapter.createdAt, 0))
            conflicts = true
        }
        return conflicts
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

    /** The downloaded chapter in the place of [chapter]: its key in its work, or its identity without a key. */
    fun occupant(chapter: DownloadedChapter): ResultRow? = occupant(chapter.libraryId, chapter.chapterKey, chapter.identity)

    fun occupant(
        libraryId: String?,
        key: String?,
        identity: ChapterIdentity,
    ): ResultRow? =
        DownloadedChaptersTable
            .selectAll()
            .where {
                if (key != null) {
                    (DownloadedChaptersTable.libraryId eq libraryId) and (DownloadedChaptersTable.chapterKey eq key)
                } else {
                    (DownloadedChaptersTable.sourceId eq identity.sourceId) and
                        (DownloadedChaptersTable.mangaId eq identity.mangaId) and
                        (DownloadedChaptersTable.chapterId eq identity.chapterId) and DownloadedChaptersTable.chapterKey.isNull()
                }
            }.singleOrNull()

    /** The effective key of a download of [identity] recorded with [recorded], in the list of [libraryId]. */
    private fun effectiveKey(
        libraryId: String,
        recorded: String?,
        identity: ChapterIdentity,
    ): String? {
        if (recorded != null &&
            ServerLibraryChaptersTable
                .selectAll()
                .where { (ServerLibraryChaptersTable.libraryId eq libraryId) and (ServerLibraryChaptersTable.chapterKey eq recorded) }
                .any()
        ) {
            return recorded
        }
        return ServerLibraryChaptersTable
            .selectAll()
            .where { (ServerLibraryChaptersTable.libraryId eq libraryId) and (ServerLibraryChaptersTable.chapterId eq identity.chapterId) }
            .firstOrNull { listedIdentity(it) == identity }
            ?.get(ServerLibraryChaptersTable.chapterKey)
    }

    private fun listedKeys(libraryId: String): Map<ChapterIdentity, String> =
        ServerLibraryChaptersTable
            .selectAll()
            .where { ServerLibraryChaptersTable.libraryId eq libraryId }
            .mapNotNull { row -> row[ServerLibraryChaptersTable.chapterKey]?.let { listedIdentity(row) to it } }
            .toMap()

    private fun listedIdentity(row: ResultRow): ChapterIdentity {
        val chapter = CatalogJson.chapter(row[ServerLibraryChaptersTable.chapterJson])
        return ChapterIdentity(chapter.reference.sourceId, chapter.mangaId, row[ServerLibraryChaptersTable.chapterId])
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
}
