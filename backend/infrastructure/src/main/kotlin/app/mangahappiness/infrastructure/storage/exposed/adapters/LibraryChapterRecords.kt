package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.ChapterDiscovery
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.services.ChapterListBusinessService
import app.mangahappiness.domain.services.ChapterReleaseBusinessService
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveryItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterUpdateItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DomainEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChapterThumbnailsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.notInSubQuery
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * The durable chapter list of library works with its discoveries, written inside the library
 * adapter's transactions. A repost shares the chapter key of the chapter it replaced, so each user's
 * read state follows it, and a discovery writes its `chapters.discovered` domain event in
 * the same transaction.
 */
internal class LibraryChapterRecords(
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val updates: ChapterUpdateEvents? = null,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    fun load(libraryId: String): List<LibraryChapter> =
        ServerLibraryChaptersTable
            .selectAll()
            .where { ServerLibraryChaptersTable.libraryId eq libraryId }
            .orderBy(ServerLibraryChaptersTable.position to SortOrder.ASC)
            .map(::domain)

    fun loadAll(libraryIds: Collection<String>): Map<String, List<LibraryChapter>> =
        if (libraryIds.isEmpty()) {
            emptyMap()
        } else {
            ServerLibraryChaptersTable
                .selectAll()
                .where { ServerLibraryChaptersTable.libraryId inList libraryIds }
                .orderBy(ServerLibraryChaptersTable.libraryId to SortOrder.ASC, ServerLibraryChaptersTable.position to SortOrder.ASC)
                .groupBy({ it[ServerLibraryChaptersTable.libraryId] }, ::domain)
        }

    /** Up to [limit] works with chapters stored without a release date, as by an older server. */
    fun withoutReleaseDates(limit: Int): List<String> =
        ServerLibraryChaptersTable
            .select(ServerLibraryChaptersTable.libraryId)
            .where { ServerLibraryChaptersTable.releaseDate.isNull() }
            .withDistinct()
            .limit(limit)
            .map { it[ServerLibraryChaptersTable.libraryId] }

    /**
     * Gives every chapter of [libraryId] stored without a release date the date its stored source
     * data gives: a repost the date of the chapter it replaced, any other chapter the date its
     * source informed, else the day it was first listed. No source is queried.
     */
    fun fillReleaseDates(libraryId: String) {
        val table = ServerLibraryChaptersTable
        val rows =
            table
                .select(table.chapterId, table.chapterJson, table.firstSeenAt, table.supersededBy, table.releaseDate)
                .where { table.libraryId eq libraryId }
                .toList()
        val stored = rows.associate { it[table.chapterId] to it[table.releaseDate]?.let(LocalDate::parse) }
        val replaced = rows.filter { it[table.supersededBy] != null }.associateBy { checkNotNull(it[table.supersededBy]) }
        val byId = rows.associateBy { it[table.chapterId] }
        val dates = mutableMapOf<String, LocalDate>()

        fun dateOf(
            id: String,
            seen: Set<String>,
        ): LocalDate =
            dates.getOrPut(id) {
                val row = byId.getValue(id)
                stored[id]
                    ?: replaced[id]?.get(table.chapterId)?.takeIf { it !in seen }?.let { dateOf(it, seen + id) }
                    ?: ChapterReleaseBusinessService.releaseDate(
                        runCatching { CatalogJson.chapter(row[table.chapterJson]).uploadedAt }.getOrNull(),
                        row[table.firstSeenAt],
                        zone,
                    )
            }
        rows.filter { it[table.releaseDate] == null }.forEach { row ->
            val id = row[table.chapterId]
            val date = dateOf(id, setOf(id))
            table.update({ (table.libraryId eq libraryId) and (table.chapterId eq id) }) { it[releaseDate] = date.toString() }
        }
    }

    /**
     * Replaces the list of [libraryId] with [details] as a baseline seen at [at]. Its local chapters
     * are kept, now naming the source work of [details], and merge into its chapters by number. After a
     * migration, the chapters whose number the previous list had keep its keys.
     */
    fun baseline(
        libraryId: String,
        details: MangaDetails,
        at: Long,
    ): List<LibraryChapter> {
        val previous = load(libraryId)
        val locals = ChapterListBusinessService.keptLocals(previous, details.manga.reference)
        ServerLibraryChaptersTable.deleteWhere { ServerLibraryChaptersTable.libraryId eq libraryId }
        val merged = ChapterListBusinessService.merge(locals, details.chapters, details.manga.title, at, baseline = true, zone = zone)
        if (previous.isEmpty()) {
            write(libraryId, merged.chapters)
            return merged.chapters
        }
        ChapterKeyLookup.keepProgress(previous)
        val chapters = ChapterListBusinessService.inheritingKeys(previous, merged.chapters, DownloadedChapterRecords.keys(libraryId))
        write(libraryId, chapters)
        return chapters
    }

    /**
     * Adds the local [chapter] to the list of [libraryId], placed by its canonical number among the
     * chapters (newest first) and last without a number. Fails when the work is gone.
     */
    fun addLocal(
        libraryId: String,
        chapter: LibraryChapter,
    ) {
        require(chapter.local)
        val list = load(libraryId)
        check(ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq libraryId }.any()) {
            "The work of a local chapter no longer exists"
        }
        val number = ChapterNumber.of(chapter.chapter)
        val at =
            number
                ?.let { wanted -> list.indexOfFirst { listed -> ChapterNumber.of(listed.chapter)?.let { it < wanted } == true } }
                ?.takeIf { it >= 0 }
                ?: list.size
        write(libraryId, list.take(at) + chapter + list.drop(at))
    }

    /** Removes from the list of [libraryId] the local chapter with [key] that no source chapter replaced, if any. */
    fun removeLocal(
        libraryId: String,
        key: String,
    ) {
        val table = ServerLibraryChaptersTable
        table.deleteWhere {
            (table.libraryId eq libraryId) and (table.chapterKey eq key) and (table.localChapter eq 1) and table.supersededBy.isNull()
        }
        forgetThumbnailsOutsideList(libraryId)
    }

    /**
     * Merges [details] into the list of [libraryId] at [now]. A work without a durable list yet
     * first takes [stored] as its baseline. Returns the discovery, or null when nothing new appeared.
     */
    fun merge(
        libraryId: String,
        stored: MangaDetails,
        details: MangaDetails,
        now: Long,
        origin: DiscoveryOrigin,
        runId: String?,
    ): ChapterDiscovery? {
        val previous =
            load(libraryId).ifEmpty {
                ChapterListBusinessService
                    .merge(
                        emptyList(),
                        stored.chapters,
                        stored.manga.title,
                        now,
                        baseline = true,
                        zone = zone,
                    ).chapters
            }
        val merged = ChapterListBusinessService.merge(previous, details.chapters, details.manga.title, now, zone = zone)
        write(libraryId, merged.chapters)
        val advances = merged.discovered.mapTo(mutableSetOf()) { it.reference.id } + merged.reposts.values
        if (advances.isNotEmpty()) {
            recordUpdates(libraryId, merged.chapters.filter { it.id in advances }, now)
            updates?.changed(libraryId)
        }
        if (merged.discovered.isEmpty()) return null
        val discovery = ChapterDiscovery(newId(), libraryId, origin, runId, now, merged.discovered)
        ChapterDiscoveriesTable.insert {
            it[discoveryId] = discovery.id
            it[ChapterDiscoveriesTable.libraryId] = libraryId
            it[ChapterDiscoveriesTable.origin] = origin.name
            it[ChapterDiscoveriesTable.runId] = runId
            it[discoveredAt] = now
            it[automationState] = PENDING
        }
        ChapterDiscoveryItemsTable.batchInsert(discovery.chapters, shouldReturnGeneratedValues = false) { chapter ->
            this[ChapterDiscoveryItemsTable.discoveryId] = discovery.id
            this[ChapterDiscoveryItemsTable.chapterId] = chapter.reference.id
            this[ChapterDiscoveryItemsTable.name] = chapter.name
            this[ChapterDiscoveryItemsTable.number] = chapter.number
            this[ChapterDiscoveryItemsTable.numberCanonical] = chapter.canonicalNumber?.text
            this[ChapterDiscoveryItemsTable.outcome] = null
            this[ChapterDiscoveryItemsTable.jobId] = null
        }
        DomainEventsTable.insert {
            it[eventId] = newId()
            it[kind] = "chapters.discovered"
            it[subjectKey] = discovery.id
            it[DomainEventsTable.libraryId] = libraryId
            it[payloadJson] = CatalogJson.encode(mapOf("discoveryId" to discovery.id))
            it[createdAt] = now
            it[dispatched] = 0
        }
        return discovery
    }

    private fun recordUpdates(
        work: String,
        chapters: List<LibraryChapter>,
        at: Long,
    ) {
        val updates = ChapterUpdateItemsTable
        for (chapter in chapters.distinctBy { it.key }) {
            updates.upsert(updates.libraryId, updates.chapterKey) {
                it[libraryId] = work
                it[chapterKey] = checkNotNull(chapter.key)
                it[chapterId] = chapter.id
                it[recordedAt] = at
            }
        }
    }

    /**
     * Writes every chapter of [list] at its position; chapters already stored keep their row. The
     * downloaded chapters of the work take the key and the number the list now gives them.
     */
    private fun write(
        libraryId: String,
        list: List<LibraryChapter>,
    ) {
        val existing =
            ServerLibraryChaptersTable
                .selectAll()
                .where { ServerLibraryChaptersTable.libraryId eq libraryId }
                .associate { it[ServerLibraryChaptersTable.chapterId] to it[ServerLibraryChaptersTable.id] }
        list.forEachIndexed { position, chapter ->
            val key = checkNotNull(chapter.key) { "A stored chapter always has a key" }
            val row = existing[chapter.id]
            if (row == null) {
                ServerLibraryChaptersTable.insert {
                    it[ServerLibraryChaptersTable.libraryId] = libraryId
                    it[chapterId] = chapter.id
                    it[chapterJson] = CatalogJson.encodeChapter(chapter.chapter)
                    it[numberCanonical] = chapter.chapter.canonicalNumber?.text
                    it[ServerLibraryChaptersTable.position] = position
                    it[firstSeenAt] = chapter.firstSeenAt
                    it[lastSeenAt] = chapter.lastSeenAt
                    it[availableAtSource] = chapter.availableAtSource.bit()
                    it[supersededBy] = chapter.supersededBy
                    it[chapterKey] = key
                    it[releaseDate] = chapter.releaseDate?.toString()
                    it[localChapter] = chapter.local.bit()
                }
            } else {
                ServerLibraryChaptersTable.update({ ServerLibraryChaptersTable.id eq row }) {
                    it[chapterJson] = CatalogJson.encodeChapter(chapter.chapter)
                    it[numberCanonical] = chapter.chapter.canonicalNumber?.text
                    it[ServerLibraryChaptersTable.position] = position
                    it[firstSeenAt] = chapter.firstSeenAt
                    it[lastSeenAt] = chapter.lastSeenAt
                    it[availableAtSource] = chapter.availableAtSource.bit()
                    it[supersededBy] = chapter.supersededBy
                    it[chapterKey] = key
                    it[releaseDate] = chapter.releaseDate?.toString()
                    it[localChapter] = chapter.local.bit()
                }
            }
        }
        DownloadedChapterRecords.align(libraryId)
        forgetThumbnailsOutsideList(libraryId)
    }

    /**
     * Deletes the stored thumbnails of chapters that left the list of [libraryId], in the transaction that
     * changed it; their files go with the next sweep of the thumbnail store, outside it.
     */
    private fun forgetThumbnailsOutsideList(libraryId: String) {
        val thumbnails = ServerLibraryChapterThumbnailsTable
        val listed =
            ServerLibraryChaptersTable
                .select(ServerLibraryChaptersTable.chapterId)
                .where { ServerLibraryChaptersTable.libraryId eq libraryId }
        thumbnails.deleteWhere { (thumbnails.libraryId eq libraryId) and (thumbnails.chapterId notInSubQuery listed) }
    }

    private fun domain(row: ResultRow): LibraryChapter {
        val chapter = CatalogJson.chapter(row[ServerLibraryChaptersTable.chapterJson])
        return LibraryChapter(
            chapter.withCanonicalNumber(ChapterNumber.parseCanonical(row[ServerLibraryChaptersTable.numberCanonical])),
            row[ServerLibraryChaptersTable.firstSeenAt],
            row[ServerLibraryChaptersTable.lastSeenAt],
            row[ServerLibraryChaptersTable.availableAtSource] == 1,
            row[ServerLibraryChaptersTable.supersededBy],
            row[ServerLibraryChaptersTable.chapterKey],
            row[ServerLibraryChaptersTable.releaseDate]?.let(LocalDate::parse),
            row[ServerLibraryChaptersTable.localChapter] == 1,
        )
    }

    private companion object {
        const val PENDING = "PENDING"
    }
}
