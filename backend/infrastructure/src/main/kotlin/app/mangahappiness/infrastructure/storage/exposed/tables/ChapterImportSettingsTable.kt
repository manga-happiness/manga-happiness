package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `chapter_import_settings` table of the business schema. */
internal object ChapterImportSettingsTable : Table("chapter_import_settings") {
    val id = integer("id").autoIncrement()
    val maxFileBytes = long("max_file_bytes")
    val maxSessionBytes = long("max_session_bytes")
    val maxFiles = integer("max_files")
    val maxPendingBytes = long("max_pending_bytes")

    override val primaryKey = PrimaryKey(id)
}
