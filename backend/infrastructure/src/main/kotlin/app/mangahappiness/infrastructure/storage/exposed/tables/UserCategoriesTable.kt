package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `user_categories` table of the business schema. */
internal object UserCategoriesTable : Table("user_categories") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val categoryId = text("category_id")
    val name = text("name")
    val nameKey = text("name_key")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(userId, nameKey)
        uniqueIndex(userId, categoryId)
        uniqueIndex(categoryId)
    }
}
