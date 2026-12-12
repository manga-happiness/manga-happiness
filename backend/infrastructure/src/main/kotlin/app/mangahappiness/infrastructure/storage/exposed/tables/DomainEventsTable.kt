package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `domain_events` table of the business schema. */
internal object DomainEventsTable : Table("domain_events") {
    val id = integer("id").autoIncrement()
    val eventId = text("event_id")
    val kind = text("kind")
    val subjectKey = text("subject_key")
    val libraryId = text("library_id").nullable()
    val payloadJson = text("payload_json")
    val createdAt = long("created_at")
    val dispatched = integer("dispatched")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(kind, subjectKey)
        uniqueIndex(eventId)
        index("domain_events_pending", false, dispatched, id)
    }
}
