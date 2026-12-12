package app.mangahappiness.application.models

data class BrowserAccess(
    val url: String,
    val expiresAt: Long,
) {
    override fun toString(): String = "BrowserAccess(redacted)"
}
