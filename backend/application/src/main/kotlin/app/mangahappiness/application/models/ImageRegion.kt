package app.mangahappiness.application.models

/** A rectangle of an image, in pixels from its top-left corner. */
data class ImageRegion(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
) {
    init {
        require(left >= 0 && top >= 0 && width > 0 && height > 0) { "Invalid image region" }
    }
}
