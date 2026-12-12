package app.mangahappiness.domain.models.runner

/** How the backend follows new runner releases; [NOTIFY] by default. */
enum class RunnerUpdatePolicy {
    /** Never contacts the release origin automatically; a manual check still may. */
    OFF,

    /** Checks periodically and shows the highest eligible release with an install action. */
    NOTIFY,

    /** Checks periodically, downloads the highest eligible release and activates it on the next start. */
    AUTOMATIC,
}
