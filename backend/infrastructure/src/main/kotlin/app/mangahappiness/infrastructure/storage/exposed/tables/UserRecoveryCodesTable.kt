package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `user_recovery_codes` table of the business schema. */
internal object UserRecoveryCodesTable : Table("user_recovery_codes") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val codeHash = text("code_hash")
    val usedAt = long("used_at").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(codeHash)
        index("user_recovery_codes_user", false, userId)
    }
}
