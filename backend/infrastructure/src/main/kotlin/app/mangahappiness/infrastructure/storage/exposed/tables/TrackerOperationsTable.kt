package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `tracker_operations` table of the business schema. */
internal object TrackerOperationsTable : Table("tracker_operations") {
    val id = integer("id").autoIncrement()
    val linkId = integer("link_id").references(TrackerLinksTable.id, onDelete = ReferenceOption.CASCADE)
    val linkRevision = long("link_revision")
    val targetChapters = integer("target_chapters")
    val attempts = integer("attempts")
    val nextAttemptAt = long("next_attempt_at")
    val lastError = text("last_error").nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    val cap = integer("cap")
    val capBound = integer("cap_bound").nullable()
    val manual = integer("manual")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(linkId)
        index("tracker_operations_due", false, nextAttemptAt)
    }
}
