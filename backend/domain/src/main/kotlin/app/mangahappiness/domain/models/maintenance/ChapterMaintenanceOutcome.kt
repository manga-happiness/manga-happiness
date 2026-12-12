package app.mangahappiness.domain.models.maintenance

/** What a maintenance run did with one chapter; every outcome but [PENDING] is final. */
enum class ChapterMaintenanceOutcome {
    /** Not processed yet (or interrupted, to be processed again from its original output). */
    PENDING,

    /** The output was changed: images converted, or moved to the target container. */
    CONVERTED,

    /**
     * The output already matched the task (every image in the target format or animated, or the
     * output already in the target container): it was not rewritten.
     */
    ALREADY,

    /** The chapter kept its original output; the item carries the error code. */
    FAILED,
}
