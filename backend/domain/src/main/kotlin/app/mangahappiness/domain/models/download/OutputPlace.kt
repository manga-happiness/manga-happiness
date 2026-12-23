package app.mangahappiness.domain.models.download

/** Where a final output lies: its work [folder] under `library/` and its [output] name in it. */
data class OutputPlace(
    val folder: String,
    val output: String,
) {
    /** The path relative to the download folder, with `/` separators. */
    val relativePath: String get() = "$LIBRARY/$folder/$output"

    companion object {
        const val LIBRARY = "library"
    }
}
