package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/**
 * The `real_time_conversion_settings` table: the list revision, the limit of simultaneous conversions and
 * whether whole CBZ files delivered by OPDS are converted too (one row).
 */
internal object RealTimeConversionSettingsTable : Table("real_time_conversion_settings") {
    val id = integer("id").autoIncrement()
    val listRevision = long("list_revision")
    val conversionSlots = integer("conversion_slots")
    val convertOpdsArchives = bool("convert_opds_archives")

    override val primaryKey = PrimaryKey(id)
}
