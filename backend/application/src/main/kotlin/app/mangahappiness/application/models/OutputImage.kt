package app.mangahappiness.application.models

/** One file of a validated final output, as listed by its manifest. */
data class OutputImage(
    val sourcePage: Int,
    val part: Int,
    val width: Int,
    val height: Int,
    val contentType: String,
    val checksum: String,
)
