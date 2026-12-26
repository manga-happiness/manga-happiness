package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.SourcePageDeliveryStore
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourcePageDeliveryTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll

internal class SourcePageDeliveryPersistenceAdapter(
    private val db: BusinessDatabase,
) : SourcePageDeliveryStore {
    override fun pageDeliverySources(): Set<String> =
        db.read { SourcePageDeliveryTable.selectAll().map { it[SourcePageDeliveryTable.sourceId] }.toSet() }

    override fun savePageDelivery(
        sourceId: String,
        allowed: Boolean,
    ): Boolean =
        db.write {
            if (SourceInstallationsTable.selectAll().where { SourceInstallationsTable.sourceId eq sourceId }.empty()) return@write false
            SourcePageDeliveryTable.deleteWhere { SourcePageDeliveryTable.sourceId eq sourceId }
            if (allowed) SourcePageDeliveryTable.insert { it[SourcePageDeliveryTable.sourceId] = sourceId }
            true
        }
}
