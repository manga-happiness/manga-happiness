package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.catalog.CatalogCacheSettings

interface CatalogCacheSettingsStore {
    fun catalogCacheSettings(): CatalogCacheSettings

    fun saveCatalogCacheSettings(settings: CatalogCacheSettings)
}
