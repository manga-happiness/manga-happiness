package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

internal object SourceProxyModesTable : Table("source_proxy_modes") {
    val id = integer("id").autoIncrement()
    val sourceId = text("source_id")
    val mode = text("mode")
    val host = text("host").nullable()
    val port = integer("port").nullable()
    val credential = text("credential").nullable()
    val credentialExpected = bool("credential_expected")
    val revision = long("revision")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sourceId)
    }
}
