package app.mangahappiness.application.models

/** Where the reader takes a chapter's images from. */
enum class ReaderOrigin(
    val wire: String,
) {
    DOWNLOADED("downloaded"),
    ONLINE("online"),
}
