package app.mangahappiness.domain.models.library

/**
 * How the accounts that follow a library work read it: the enabled accounts with the work in their
 * personal library ([followers]), whether one of them read every chapter available at the source
 * ([caughtUp]) and whether one of them started reading it ([started]).
 */
data class WorkReadingSummary(
    val followers: Int = 0,
    val caughtUp: Boolean = false,
    val started: Boolean = false,
) {
    companion object {
        val NONE = WorkReadingSummary()
    }
}
