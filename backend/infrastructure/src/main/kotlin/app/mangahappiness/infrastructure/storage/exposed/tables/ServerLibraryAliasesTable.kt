package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `server_library_aliases` table of the business schema. */
internal object ServerLibraryAliasesTable : Table("server_library_aliases") {
    val id = integer("id").autoIncrement()
    val sourceId = text("source_id")
    val mangaId = text("manga_id")
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sourceId, mangaId)
    }
}
