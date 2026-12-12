package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import kotlinx.serialization.Serializable

@Serializable
data class CatalogCacheSettingsBody(
    val searchTtlMinutes: Long = 30,
    val detailsTtlMinutes: Long = 30,
) {
    fun settings() = CatalogCacheSettings(searchTtlMinutes, detailsTtlMinutes)

    companion object {
        fun of(value: CatalogCacheSettings) = CatalogCacheSettingsBody(value.searchTtlMinutes, value.detailsTtlMinutes)
    }
}
