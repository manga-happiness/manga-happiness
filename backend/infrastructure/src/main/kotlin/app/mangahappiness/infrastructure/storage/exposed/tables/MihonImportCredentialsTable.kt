package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `mihon_import_credentials` table of the business schema. */
internal object MihonImportCredentialsTable : Table("mihon_import_credentials") {
    val id = integer("id").autoIncrement()
    val sessionId = text("session_id").references(MihonImportSessionsTable.publicId, onDelete = ReferenceOption.CASCADE)
    val provider = text("provider")
    val state = text("state")
    val accountId = text("account_id").nullable()
    val accountName = text("account_name").nullable()
    val accessToken = text("access_token")
    val refreshToken = text("refresh_token").nullable()
    val expiresAt = long("expires_at").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sessionId, provider)
    }
}
