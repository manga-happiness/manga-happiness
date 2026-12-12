package app.mangahappiness.domain.models.progress

/** One image of a downloaded chapter as a page stream numbers it: its source page and split part. */
data class StreamImage(
    val sourcePage: Int,
    val part: Int,
)
