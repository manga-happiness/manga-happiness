package app.mangahappiness.server.routes.opds

/** An entry of an OPDS feed: a navigation item, a work or a chapter; [updated] in epoch milliseconds. */
internal data class OpdsAtomEntry(
    val id: String,
    val title: String,
    val updated: Long,
    val content: String? = null,
    val author: String? = null,
    val links: List<OpdsAtomLink> = emptyList(),
)
