package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `user_library_entry_categories` table of the business schema. */
internal object UserLibraryEntryCategoriesTable : Table("user_library_entry_categories") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id")
    val libraryId = text("library_id")
    val categoryId = text("category_id")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(userId, libraryId, categoryId)
        index("user_library_entry_categories_category", false, userId, categoryId)
        foreignKey(userId to UserCategoriesTable.userId, categoryId to UserCategoriesTable.categoryId, onDelete = ReferenceOption.CASCADE)
        foreignKey(
            userId to UserLibraryEntriesTable.userId,
            libraryId to UserLibraryEntriesTable.libraryId,
            onDelete = ReferenceOption.CASCADE,
        )
    }
}
