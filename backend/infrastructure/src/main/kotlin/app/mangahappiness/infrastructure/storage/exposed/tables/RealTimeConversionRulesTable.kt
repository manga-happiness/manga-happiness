package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `real_time_conversion_rules` table: the ordered real-time conversion rules. */
internal object RealTimeConversionRulesTable : Table("real_time_conversion_rules") {
    val id = integer("id").autoIncrement()
    val stableKey = text("stable_key")
    val position = integer("position")
    val enabled = bool("enabled")
    val origin = text("origin")
    val targetFormat = text("target_format").nullable()
    val quality = integer("quality").nullable()
    val revision = long("revision")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(stableKey)
        uniqueIndex(position)
    }
}
