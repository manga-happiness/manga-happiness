package app.mangahappiness.application.models

/**
 * One image of a chapter in reading order. [index] is its 0-based position; split parts of one
 * source page are consecutive images with the same [sourcePage] and parts from 1. Dimensions and
 * type are known for downloaded images only.
 */
data class ReaderImage(
    val index: Int,
    val sourcePage: Int,
    val part: Int,
    val width: Int? = null,
    val height: Int? = null,
    val contentType: String? = null,
)
