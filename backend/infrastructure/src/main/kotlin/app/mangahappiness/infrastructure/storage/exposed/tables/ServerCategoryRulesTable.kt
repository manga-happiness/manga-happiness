package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `server_category_rules` table of the business schema. */
internal object ServerCategoryRulesTable : Table("server_category_rules") {
    val id = integer("id").autoIncrement()
    val ruleKey = text("rule_key")
    val mode = text("mode")
    val categoryId = text("category_id").references(ServerCategoriesTable.categoryId, onDelete = ReferenceOption.CASCADE).nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("server_category_rules_key", false, ruleKey)
    }
}
