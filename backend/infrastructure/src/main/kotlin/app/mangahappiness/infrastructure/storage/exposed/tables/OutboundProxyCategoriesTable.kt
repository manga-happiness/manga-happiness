package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

internal object OutboundProxyCategoriesTable : Table("outbound_proxy_categories") {
    val id = integer("id").autoIncrement()
    val proxyId = integer("proxy_id").references(OutboundProxiesTable.id, onDelete = ReferenceOption.CASCADE)
    val category = text("category")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(proxyId, category)
    }
}
