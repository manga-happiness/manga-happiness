package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `server_default_categories` table of the business schema. */
internal object ServerDefaultCategoriesTable : Table("server_default_categories") {
    val id = integer("id").autoIncrement()
    val categoryId = text("category_id").references(ServerCategoriesTable.categoryId, onDelete = ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(categoryId)
    }
}
