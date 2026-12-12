package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `source_job_cleanup` table of the business schema. */
internal object SourceJobCleanupTable : Table("source_job_cleanup") {
    val id = integer("id").autoIncrement()
    val operationId = text("operation_id").references(SourceOperationsTable.externalId, onDelete = ReferenceOption.NO_ACTION)
    val jobId = text("job_id").references(JobsTable.externalId, onDelete = ReferenceOption.NO_ACTION)
    val cancelledRevision = long("cancelled_revision")
    val complete = integer("complete")
    val errorCode = text("error_code").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(operationId, jobId)
    }
}
