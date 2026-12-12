package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryAliasesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll

/** Library lookups shared by adapters, read inside the caller's transaction. */
internal object LibraryWorks {
    /** The entry bound to the upstream work [sourceId]/[mangaId], if any. */
    fun boundLibraryId(
        sourceId: String,
        mangaId: String,
    ): String? =
        ServerLibraryEntriesTable
            .selectAll()
            .where { (ServerLibraryEntriesTable.sourceId eq sourceId) and (ServerLibraryEntriesTable.mangaId eq mangaId) }
            .singleOrNull()
            ?.get(ServerLibraryEntriesTable.libraryId)

    /** The entry an earlier binding of [sourceId]/[mangaId] still names, if any. */
    fun aliasedLibraryId(
        sourceId: String,
        mangaId: String,
    ): String? =
        ServerLibraryAliasesTable
            .selectAll()
            .where { (ServerLibraryAliasesTable.sourceId eq sourceId) and (ServerLibraryAliasesTable.mangaId eq mangaId) }
            .singleOrNull()
            ?.get(ServerLibraryAliasesTable.libraryId)

    /** The entry bound to or aliased by the upstream work, if any. */
    fun libraryId(
        sourceId: String,
        mangaId: String,
    ): String? = boundLibraryId(sourceId, mangaId) ?: aliasedLibraryId(sourceId, mangaId)
}
