package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `log_settings` table of the business schema. */
internal object LogSettingsTable : Table("log_settings") {
    val id = integer("id").autoIncrement()
    val bufferMegabytes = integer("buffer_megabytes")

    override val primaryKey = PrimaryKey(id)
}
