package app.mangahappiness.infrastructure.storage

/** Points of [ChapterOutputRewriter]'s swap that tests observe (to snapshot the disk or race a deletion). */
internal enum class RewriteStep {
    /** The new output was validated and the guard taken; the record is not re-read yet. */
    GUARDED,

    /** The record and the current output were checked; nothing was moved and no marker exists yet. */
    CHECKED,

    /** Folder swap: the marker is durable; the original is still in place. */
    MARKER_WRITTEN,

    /** Folder swap: the original moved into the work folder; the chapter's place is empty. */
    ORIGINAL_MOVED,

    /** Folder swap: the new output is in place; the original and the marker are not deleted yet. */
    REPLACED,

    /** Container conversion: the marker `container.json` is durable; nothing was moved. */
    CONTAINER_MARKED,

    /** Container conversion: the new output is at its place in the other container; the record still names the original. */
    CONTAINER_MOVED,

    /** Container conversion: the record names the new output; the original is not deleted yet. */
    COMMITTED,

    /**
     * Container conversion: the original is about to be deleted. A test that throws here stands for a
     * deletion that fails (a file in use), which leaves the marker for a later settlement.
     */
    ORIGINAL_DELETING,
}
