package app.mangahappiness.domain.models.progress

/** A library work's reading summary for one user: the [next] action and its listed chapters not read ([unread]). */
data class LibraryReading(
    val next: NextReading,
    val unread: Int,
) {
    init {
        require(unread >= 0)
    }
}
