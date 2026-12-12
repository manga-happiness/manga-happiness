package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `queue_events` table of the business schema. */
internal object QueueEventsTable : Table("queue_events") {
    val id = integer("id").autoIncrement()
    val kind = text("kind")
    val jobId = text("job_id").nullable()
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(id)
}
