package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `real_time_conversion_rule_consumers` table: the consumers each rule names. */
internal object RealTimeConversionRuleConsumersTable : Table("real_time_conversion_rule_consumers") {
    val id = integer("id").autoIncrement()
    val ruleId = integer("rule_id").references(RealTimeConversionRulesTable.id, onDelete = ReferenceOption.CASCADE)
    val consumer = text("consumer")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(ruleId, consumer)
    }
}
