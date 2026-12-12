package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `server_library_entry_categories` table of the business schema. */
internal object ServerLibraryEntryCategoriesTable : Table("server_library_entry_categories") {
    val id = integer("id").autoIncrement()
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)
    val categoryId = text("category_id").references(ServerCategoriesTable.categoryId, onDelete = ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(libraryId, categoryId)
        index("server_library_entry_categories_category", false, categoryId)
    }
}
