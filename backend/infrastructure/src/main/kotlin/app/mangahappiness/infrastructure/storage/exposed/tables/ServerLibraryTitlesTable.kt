package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `server_library_titles` table of the business schema: the alternative names of library works. */
internal object ServerLibraryTitlesTable : Table("server_library_titles") {
    val id = integer("id").autoIncrement()
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)
    val title = text("title")

    /** The name as searches compare it, so they never fold the stored names again. */
    val folded = text("folded")
    val origin = text("origin")

    /** A name of the source a person removed, remembered so that no refresh brings it back. */
    val removed = bool("removed")
    val position = integer("position")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(libraryId, folded)
    }
}
