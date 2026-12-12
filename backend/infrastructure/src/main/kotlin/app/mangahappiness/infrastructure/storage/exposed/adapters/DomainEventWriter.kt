package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.tables.DomainEventsTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.UUID

/**
 * Writes webhook domain events in the transaction of the change that produces them. An event is
 * unique by kind and subject, so writing it again is ignored.
 */
internal class DomainEventWriter(
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    fun append(
        kind: String,
        subject: String,
        libraryId: String?,
        payload: Map<String, Any?>,
    ) {
        val exists =
            DomainEventsTable.selectAll().where { (DomainEventsTable.kind eq kind) and (DomainEventsTable.subjectKey eq subject) }.any()
        if (exists) return
        DomainEventsTable.insert {
            it[eventId] = newId()
            it[DomainEventsTable.kind] = kind
            it[subjectKey] = subject
            it[DomainEventsTable.libraryId] = libraryId
            it[payloadJson] = CatalogJson.encode(payload)
            it[createdAt] = now()
            it[dispatched] = 0
        }
    }
}
