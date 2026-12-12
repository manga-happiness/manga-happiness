package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull

/** The `reader_work_preferences` table of the business schema. */
internal object ReaderWorkPreferencesTable : Table("reader_work_preferences") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE).nullable()
    val sourceId = text("source_id").nullable()
    val mangaId = text("manga_id").nullable()
    val mode = text("mode")
    val direction = text("direction")
    val doublePage = integer("double_page")
    val doublePageStart = integer("double_page_start")
    val fit = text("fit")
    val updatedAt = long("updated_at")

    override val primaryKey = PrimaryKey(id)

    init {
        index("reader_work_preferences_entry", false, libraryId)
        index("reader_work_preferences_source", true, userId, sourceId, mangaId, filterCondition = { libraryId.isNull() })
        index("reader_work_preferences_library", true, userId, libraryId, filterCondition = { libraryId.isNotNull() })
    }
}
