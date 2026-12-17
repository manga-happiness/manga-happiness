package app.mangahappiness.application.models

/** A connection whose periodic library synchronization is due, with its owner's public id. */
data class DueLibrarySync(
    val userId: String,
    val connectionId: String,
)
