package app.mangahappiness.application.models

/** A rendered webhook request; header values are private and never logged. */
data class RenderedRequest(
    val method: String,
    val url: String,
    val headers: List<Pair<String, String>>,
    val body: String?,
) {
    override fun toString(): String = "RenderedRequest($method)"
}
