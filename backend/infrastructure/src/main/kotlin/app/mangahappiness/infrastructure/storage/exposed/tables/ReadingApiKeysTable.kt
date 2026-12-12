package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `reading_api_keys` table of the business schema. */
internal object ReadingApiKeysTable : Table("reading_api_keys") {
    val id = integer("id").autoIncrement()
    val keyId = text("key_id")
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val name = text("name")
    val secretHash = text("secret_hash")
    val createdAt = long("created_at")
    val scopes = text("scopes").default("[]")
    val opdsRecordProgress = bool("opds_record_progress").default(true)
    val opdsMarkReadOnDownload = bool("opds_mark_read_on_download").default(false)
    val opdsTitleState = bool("opds_title_state").default(true)
    val opdsCbzMediaType = text("opds_cbz_media_type").default("MODERN")
    val opdsAutomations = text("opds_automations").default("[]")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(secretHash)
        uniqueIndex(keyId)
        index("reading_api_keys_user", false, userId)
    }
}
