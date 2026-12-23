package app.mangahappiness.application.models

/** The filters of the update errors page, which its bulk actions follow too. */
data class UpdateErrorFilter(
    val status: StatusFilter? = null,
    val hideNsfw: Boolean = false,
)
