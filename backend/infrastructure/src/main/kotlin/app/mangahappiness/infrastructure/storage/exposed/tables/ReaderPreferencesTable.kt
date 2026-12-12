package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `reader_preferences` table of the business schema. */
internal object ReaderPreferencesTable : Table("reader_preferences") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val mode = text("mode")
    val direction = text("direction")
    val doublePage = integer("double_page")
    val doublePageStart = integer("double_page_start")
    val fit = text("fit")
    val updatedAt = long("updated_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(userId)
    }
}
