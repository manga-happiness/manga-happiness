package app.mangahappiness.application.models

/** How a download output found in the download folder ends up: linked, adopted, assigned by hand, pending or deleted. */
enum class RestoreOutputState {
    LINKED,
    ADOPTED,
    ASSIGNED,
    PENDING,
    DELETE,
}
