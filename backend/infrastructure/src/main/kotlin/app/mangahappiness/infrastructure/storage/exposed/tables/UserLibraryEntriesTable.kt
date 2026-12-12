package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `user_library_entries` table of the business schema. */
internal object UserLibraryEntriesTable : Table("user_library_entries") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(userId, libraryId)
        index("user_library_entries_work", false, libraryId, userId)
    }
}
