package app.mangahappiness.application.models

data class InitialCookie(
    val url: String,
    val cookie: String,
) {
    override fun toString(): String = "InitialCookie(redacted)"
}
