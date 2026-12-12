package app.mangahappiness.domain.models.catalog

data class CatalogCacheSettings(
    val searchTtlMinutes: Long = 30,
    val detailsTtlMinutes: Long = 30,
) {
    init {
        require(searchTtlMinutes in 1..MAX_TTL_MINUTES && detailsTtlMinutes in 1..MAX_TTL_MINUTES)
    }

    companion object {
        const val MAX_TTL_MINUTES: Long = Long.MAX_VALUE / 60_000
    }
}
