package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll

/**
 * The chapter key of a chapter identity, read inside the caller's transaction: the work
 * bound to or aliased by the identity's upstream work, then the version of its durable list with the
 * identity. Works outside the library, and chapters their list never had, have none.
 */
internal object ChapterKeyLookup {
    /** One chapter key with every version of it in its work's list. */
    data class Lineage(
        val key: String,
        val versions: Set<ChapterIdentity>,
    )

    fun key(identity: ChapterIdentity): String? = version(identity)?.get(ServerLibraryChaptersTable.chapterKey)

    fun lineage(identity: ChapterIdentity): Lineage? {
        val version = version(identity) ?: return null
        val key = version[ServerLibraryChaptersTable.chapterKey] ?: return null
        val versions =
            ServerLibraryChaptersTable
                .selectAll()
                .where {
                    (ServerLibraryChaptersTable.libraryId eq version[ServerLibraryChaptersTable.libraryId]) and
                        (ServerLibraryChaptersTable.chapterKey eq key)
                }.mapTo(linkedSetOf(), ::identity)
        return Lineage(key, versions + identity)
    }

    /**
     * The key of every version listed by the work bound to or aliased by the upstream work
     * [sourceId]/[mangaId], or null when it is not in the library.
     */
    fun work(
        sourceId: String,
        mangaId: String,
    ): Map<ChapterIdentity, String>? {
        val libraryId = LibraryWorks.libraryId(sourceId, mangaId) ?: return null
        return ServerLibraryChaptersTable
            .selectAll()
            .where { ServerLibraryChaptersTable.libraryId eq libraryId }
            .orderBy(ServerLibraryChaptersTable.position to SortOrder.ASC)
            .mapNotNull { row -> row[ServerLibraryChaptersTable.chapterKey]?.let { identity(row) to it } }
            .toMap()
    }

    private fun version(identity: ChapterIdentity): ResultRow? {
        val libraryId = LibraryWorks.libraryId(identity.sourceId, identity.mangaId) ?: return null
        return ServerLibraryChaptersTable
            .selectAll()
            .where { (ServerLibraryChaptersTable.libraryId eq libraryId) and (ServerLibraryChaptersTable.chapterId eq identity.chapterId) }
            .singleOrNull()
            ?.takeIf { identity(it) == identity }
    }

    private fun identity(row: ResultRow): ChapterIdentity {
        val chapter = CatalogJson.chapter(row[ServerLibraryChaptersTable.chapterJson])
        return ChapterIdentity(chapter.reference.sourceId, chapter.mangaId, row[ServerLibraryChaptersTable.chapterId])
    }
}
