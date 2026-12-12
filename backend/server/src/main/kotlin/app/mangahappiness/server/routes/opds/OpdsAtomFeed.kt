package app.mangahappiness.server.routes.opds

/** An OPDS 1.2 feed: navigation ([acquisition] false) or acquisition, with its links and entries. */
internal data class OpdsAtomFeed(
    val id: String,
    val title: String,
    val updated: Long,
    val acquisition: Boolean,
    val links: List<OpdsAtomLink>,
    val entries: List<OpdsAtomEntry>,
) {
    val type: String get() = if (acquisition) OpdsAtomWriter.ACQUISITION else OpdsAtomWriter.NAVIGATION
}
