package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.notInList

/** The `source_operations` table of the business schema. */
internal object SourceOperationsTable : Table("source_operations") {
    val id = integer("id").autoIncrement()
    val externalId = text("external_id")
    val sourceId = text("source_id")
    val kind = text("kind")
    val phase = text("phase")
    val expectedInstallationRevision = text("expected_installation_revision").nullable()
    val targetRevision = text("target_revision").nullable()
    val targetJson = text("target_json").nullable()
    val repositoryId = text("repository_id").references(SourceRepositoriesTable.externalId, onDelete = ReferenceOption.SET_NULL).nullable()
    val originUrl = text("origin_url").nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    val revision = long("revision")
    val preparedHash = text("prepared_hash").nullable()
    val errorCode = text("error_code").nullable()
    val cancelRequested = integer("cancel_requested")
    val offerId = text("offer_id").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(externalId)
        index("source_operations_prepared_hash", false, preparedHash, filterCondition = {
            phase notInList
                listOf("SUCCEEDED", "FAILED", "CANCELLED")
        })
        index(
            "one_active_source_operation",
            true,
            sourceId,
            filterCondition = { phase notInList listOf("SUCCEEDED", "FAILED", "CANCELLED") },
        )
    }
}
