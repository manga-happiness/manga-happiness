package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `source_repositories` table of the business schema. */
internal object SourceRepositoriesTable : Table("source_repositories") {
    val id = integer("id").autoIncrement()
    val externalId = text("external_id")
    val url = text("url")
    val createdAt = long("created_at")
    val revision = long("revision")
    val queryRevision = long("query_revision")
    val catalogRevision = long("catalog_revision")
    val lastAttemptAt = long("last_attempt_at").nullable()
    val lastSuccessAt = long("last_success_at").nullable()
    val errorCode = text("error_code").nullable()
    val name = text("name").nullable()
    val previousUrlsJson = text("previous_urls_json")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(url)
        uniqueIndex(externalId)
    }
}
