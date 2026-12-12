package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `source_admission_barriers` table of the business schema. */
internal object SourceAdmissionBarriersTable : Table("source_admission_barriers") {
    val id = integer("id").autoIncrement()
    val sourceId = text("source_id")
    val operationId = text("operation_id").references(SourceOperationsTable.externalId, onDelete = ReferenceOption.NO_ACTION)
    val kind = text("kind")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(operationId)
        uniqueIndex(sourceId)
    }
}
