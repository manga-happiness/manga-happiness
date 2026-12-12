package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `real_time_conversion_rule_sources` table: the "convert only from" formats of each converting rule. */
internal object RealTimeConversionRuleSourcesTable : Table("real_time_conversion_rule_sources") {
    val id = integer("id").autoIncrement()
    val ruleId = integer("rule_id").references(RealTimeConversionRulesTable.id, onDelete = ReferenceOption.CASCADE)
    val format = text("format")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(ruleId, format)
    }
}
