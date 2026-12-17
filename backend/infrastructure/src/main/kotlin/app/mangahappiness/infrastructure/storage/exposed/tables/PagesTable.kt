package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `pages` table of the business schema. */
internal object PagesTable : Table("pages") {
    val id = integer("id").autoIncrement()
    val jobId = text("job_id").references(JobsTable.externalId, onDelete = ReferenceOption.CASCADE)
    val externalId = text("external_id")
    val sourceIndex = integer("source_index")
    val referenceJson = text("reference_json")
    val status = text("status")
    val attempts = integer("attempts")
    val operationId = text("operation_id").nullable()
    val leaseOwner = text("lease_owner").nullable()
    val leaseExpiresAt = long("lease_expires_at").nullable()
    val fileName = text("file_name").nullable()
    val contentType = text("content_type").nullable()
    val bytes = long("bytes").nullable()
    val checksum = text("checksum").nullable()
    val errorCode = text("error_code").nullable()
    val nextAttemptAt = long("next_attempt_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(jobId, sourceIndex)
        uniqueIndex(jobId, externalId)
        index("pages_status", false, status, jobId)
    }
}
