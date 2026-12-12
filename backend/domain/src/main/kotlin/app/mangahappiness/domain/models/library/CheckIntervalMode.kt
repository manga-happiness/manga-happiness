package app.mangahappiness.domain.models.library

/** Whether a work's check interval is computed, fixed by a curator or turned off. */
enum class CheckIntervalMode {
    AUTO,
    FIXED,
    DISABLED,
}
