package app.mangahappiness.application.models

/** Result of a bulk deletion: bytes freed, items removed and items kept because they could not be deleted. */
data class StorageCleanup(
    val freedBytes: Long,
    val removed: Int,
    val failed: Int,
)
