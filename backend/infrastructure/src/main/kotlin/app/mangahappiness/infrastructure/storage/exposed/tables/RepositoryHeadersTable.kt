package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `repository_headers` table of the business schema. */
internal object RepositoryHeadersTable : Table("repository_headers") {
    val id = integer("id").autoIncrement()
    val url = text("url")
    val headers = text("headers")
    val updatedAt = long("updated_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(url)
    }
}
