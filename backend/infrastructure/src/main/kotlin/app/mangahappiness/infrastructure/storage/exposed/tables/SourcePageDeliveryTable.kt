package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `source_page_delivery` table of the business schema: one row per source whose pages a solver may deliver. */
internal object SourcePageDeliveryTable : Table("source_page_delivery") {
    val id = integer("id").autoIncrement()
    val sourceId = text("source_id")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sourceId)
    }
}
