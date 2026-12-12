package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

internal object ProxySettingsTable : Table("proxy_settings") {
    val id = integer("id").autoIncrement()
    val listRevision = long("list_revision")

    override val primaryKey = PrimaryKey(id)
}
