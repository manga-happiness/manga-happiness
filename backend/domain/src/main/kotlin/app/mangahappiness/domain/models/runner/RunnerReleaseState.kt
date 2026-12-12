package app.mangahappiness.domain.models.runner

/** A downloaded and verified runner release. */
enum class RunnerReleaseState {
    /** Stored and verified; not the one the next start uses. */
    AVAILABLE,

    /** Used by the next runner start. At most one release is active; none means the bundled runner. */
    ACTIVE,

    /** Rolled back after failing to start; never offered again automatically. */
    REJECTED,
}
