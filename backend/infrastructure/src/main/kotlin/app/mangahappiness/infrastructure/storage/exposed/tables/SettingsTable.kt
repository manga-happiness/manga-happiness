package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `settings` table of the business schema. */
internal object SettingsTable : Table("settings") {
    val id = integer("id").autoIncrement()
    val maxSources = integer("max_sources")
    val maxPages = integer("max_pages")
    val splitTarget = integer("split_target")
    val saveCbz = integer("save_cbz")
    val splitTall = integer("split_tall")
    val imageFormat = text("image_format").nullable()
    val imageQuality = integer("image_quality")
    val imageSourceFormats = text("image_source_formats").nullable()

    override val primaryKey = PrimaryKey(id)
}
