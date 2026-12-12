package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `user_default_categories` table of the business schema. */
internal object UserDefaultCategoriesTable : Table("user_default_categories") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id")
    val categoryId = text("category_id")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(userId, categoryId)
        foreignKey(userId to UserCategoriesTable.userId, categoryId to UserCategoriesTable.categoryId, onDelete = ReferenceOption.CASCADE)
    }
}
