package app.mangahappiness.domain.models.library

/**
 * One alternative name of a library work. A name of the source a person [removed] stays recorded, so
 * no refresh or migration brings it back.
 */
data class WorkTitle(
    val title: String,
    val origin: WorkTitleOrigin,
    val removed: Boolean = false,
)
