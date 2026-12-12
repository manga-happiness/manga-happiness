package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `attempts` table of the business schema. */
internal object AttemptsTable : Table("attempts") {
    val id = integer("id").autoIncrement()
    val externalId = text("external_id")
    val jobId = text("job_id")
    val pageId = text("page_id")
    val operationId = text("operation_id")
    val startedAt = long("started_at")
    val expiresAt = long("expires_at")
    val status = text("status")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(externalId)
        foreignKey(jobId to PagesTable.jobId, pageId to PagesTable.externalId, onDelete = ReferenceOption.CASCADE)
    }
}
