package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.isNotNull

/** The `library_update_errors` table of the business schema. */
internal object LibraryUpdateErrorsTable : Table("library_update_errors") {
    val id = integer("id").autoIncrement()
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)

    /** Why the latest check failed; null while the work only waits for its verification. */
    val code = text("code").nullable()
    val httpStatus = integer("http_status").nullable()
    val failedAt = long("failed_at").nullable()

    /** The verification whose end decides whether the work failed. */
    val waitingInterventionId = text("waiting_intervention_id").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(libraryId)
        index("library_update_errors_waiting", false, waitingInterventionId, filterCondition = { waitingInterventionId.isNotNull() })
    }
}
