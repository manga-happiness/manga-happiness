package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `server_categories` table of the business schema. */
internal object ServerCategoriesTable : Table("server_categories") {
    val id = integer("id").autoIncrement()
    val categoryId = text("category_id")
    val name = text("name")
    val nameKey = text("name_key")
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(nameKey)
        uniqueIndex(categoryId)
    }
}
