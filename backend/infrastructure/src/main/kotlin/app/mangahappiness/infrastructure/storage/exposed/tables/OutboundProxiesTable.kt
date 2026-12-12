package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

internal object OutboundProxiesTable : Table("outbound_proxies") {
    val id = integer("id").autoIncrement()
    val stableKey = text("stable_key")
    val position = integer("position")
    val name = text("name")
    val enabled = bool("enabled")
    val host = text("host")
    val port = integer("port")
    val allCategories = bool("all_categories")
    val credential = text("credential").nullable()
    val credentialExpected = bool("credential_expected")
    val revision = long("revision")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(stableKey)
        uniqueIndex(position)
    }
}
