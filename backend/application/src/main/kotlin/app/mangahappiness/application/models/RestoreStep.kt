package app.mangahappiness.application.models

/** The steps of a restore session, in order; nothing replaces the server state before [APPLYING]. */
enum class RestoreStep {
    FILE,
    ANALYSIS,
    SOURCES,
    WORKS,
    DOWNLOADS,
    CONFIRM,
    APPLYING,
    REPORT,
}
