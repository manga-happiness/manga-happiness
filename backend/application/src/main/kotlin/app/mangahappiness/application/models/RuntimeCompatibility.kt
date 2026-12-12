package app.mangahappiness.application.models

/** Public compatibility of the runner; `code` is the typed reason when it is not compatible. */
data class RuntimeCompatibility(
    val state: RuntimeCompatibilityState,
    val code: String? = null,
)
