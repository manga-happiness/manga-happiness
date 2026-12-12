package app.mangahappiness.application

import app.mangahappiness.application.models.StorageCleanup

/** Typed storage management failures; a partial cleanup carries what was actually removed. */
class StorageFailure(
    val code: String,
    val cleanup: StorageCleanup? = null,
) : RuntimeException("Storage management: $code")
