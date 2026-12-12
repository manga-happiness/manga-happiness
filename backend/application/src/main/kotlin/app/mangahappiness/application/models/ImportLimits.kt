package app.mangahappiness.application.models

/** The published limits of a chapter import session; [expiryMillis] is how long a session lasts without activity. */
data class ImportLimits(
    val maxFileBytes: Long = 2L * 1024 * 1024 * 1024,
    val maxSessionBytes: Long = 20L * 1024 * 1024 * 1024,
    val maxFiles: Int = 20_000,
    val maxItems: Int = 1_000,
    val expiryMillis: Long = 24L * 60 * 60 * 1000,
)
