package app.mangahappiness.application.models

/**
 * Where a chapter's images were converted, as its log lines name it: [label], and [failure], what
 * happened to the chapter when its conversion failed.
 */
enum class ChapterConversionOrigin(
    val label: String,
    val failure: String,
) {
    /** The conversion of an existing output by the maintenance tab. */
    MAINTENANCE("maintenance", "kept its original output"),

    /** The conversion while a download or an import saves the chapter. */
    SAVE("save", "was saved unconverted"),
}
