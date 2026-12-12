package app.mangahappiness.application

/**
 * When the next scheduled work needs the runner (a chapter check round or a download retry), so an
 * idle runner whose next need falls inside the idle period stays up instead of stopping and starting
 * again.
 */
fun interface RunnerScheduledNeeds {
    /** Epoch milliseconds of the next scheduled need, or null when nothing is scheduled. */
    fun nextNeedAt(): Long?
}
