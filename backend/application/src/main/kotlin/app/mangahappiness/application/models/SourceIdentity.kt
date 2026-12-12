package app.mangahappiness.application.models

data class SourceIdentity(
    val userAgent: String,
    val policy: String = "fixed",
    val cookies: List<InitialCookie> = emptyList(),
) {
    override fun toString(): String = "SourceIdentity(redacted)"
}
