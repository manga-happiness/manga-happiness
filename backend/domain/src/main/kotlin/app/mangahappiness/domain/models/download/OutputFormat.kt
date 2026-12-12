package app.mangahappiness.domain.models.download

/** How a final output is stored: a folder of images or a CBZ archive. */
enum class OutputFormat {
    FOLDER,
    CBZ,
    ;

    companion object {
        fun of(saveAsCbz: Boolean): OutputFormat = if (saveAsCbz) CBZ else FOLDER
    }
}
