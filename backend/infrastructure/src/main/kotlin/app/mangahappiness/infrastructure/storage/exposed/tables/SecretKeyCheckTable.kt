package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `secret_key_check` table of the business schema. */
internal object SecretKeyCheckTable : Table("secret_key_check") {
    val id = integer("id").autoIncrement()
    val checkValue = text("check_value")
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(id)
}
