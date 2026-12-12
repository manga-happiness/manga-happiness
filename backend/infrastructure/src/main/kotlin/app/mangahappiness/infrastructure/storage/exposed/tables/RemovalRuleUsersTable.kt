package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `removal_rule_users` table of the business schema. */
internal object RemovalRuleUsersTable : Table("removal_rule_users") {
    val id = integer("id").autoIncrement()
    val userId = text("user_id").references(UsersTable.publicId, onDelete = ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(userId)
    }
}
