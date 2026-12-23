package app.mangahappiness.application.models

/** One row of the update errors page, with the address of the work's library cover. */
data class UpdateErrorWork(
    val error: PendingUpdateError,
    val coverUrl: String?,
)
