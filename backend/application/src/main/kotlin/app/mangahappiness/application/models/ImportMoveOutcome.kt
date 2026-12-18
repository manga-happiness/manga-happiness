package app.mangahappiness.application.models

/** What a move in the import queue did: it [MOVED], or one of the two imports left the queue ([CHANGED]), or the import is being applied ([RUNNING]). */
enum class ImportMoveOutcome {
    MOVED,
    CHANGED,
    RUNNING,
}
