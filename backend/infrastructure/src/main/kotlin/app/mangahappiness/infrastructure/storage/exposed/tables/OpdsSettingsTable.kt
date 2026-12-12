package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `opds_settings` table: whether the server serves the OPDS catalog (one row). */
internal object OpdsSettingsTable : Table("opds_settings") {
    val id = integer("id").autoIncrement()
    val allowed = bool("allowed")

    override val primaryKey = PrimaryKey(id)
}
