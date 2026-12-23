package app.mangahappiness.application.models

/** How many listed works failed for one reason; each HTTP status is a reason of its own. */
data class UpdateErrorGroup(
    val code: String,
    val httpStatus: Int?,
    val count: Int,
)
