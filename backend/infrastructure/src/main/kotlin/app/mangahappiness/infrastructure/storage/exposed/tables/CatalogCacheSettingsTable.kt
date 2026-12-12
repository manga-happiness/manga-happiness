package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `catalog_cache_settings` table of the business schema. */
internal object CatalogCacheSettingsTable : Table("catalog_cache_settings") {
    val id = integer("id").autoIncrement()
    val searchTtlMinutes = long("search_ttl_minutes")
    val detailsTtlMinutes = long("details_ttl_minutes")

    override val primaryKey = PrimaryKey(id)
}
