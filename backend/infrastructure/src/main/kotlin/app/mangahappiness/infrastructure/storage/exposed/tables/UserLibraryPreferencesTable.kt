package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `user_library_preferences` table of the business schema. */
internal object UserLibraryPreferencesTable : Table("user_library_preferences") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val autoAdd = bool("auto_add")
    val personalFiltersJson = text("personal_filters_json").nullable()
    val serverFiltersJson = text("server_filters_json").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(userId)
    }
}
