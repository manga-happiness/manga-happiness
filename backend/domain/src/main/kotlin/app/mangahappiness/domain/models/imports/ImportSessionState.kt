package app.mangahappiness.domain.models.imports

/**
 * The step a chapter import session is in. A draft receives files while [UPLOADING], is read while
 * [ANALYZING] and reviewed in [REVIEW]. A confirmed session waits in the server queue as [QUEUED],
 * is applied while [APPLYING] and is skipped by the queue while [PAUSED]. It ends in the history as
 * [DONE] or [CANCELLED]. A [DISCARDED] session has no files left.
 */
enum class ImportSessionState {
    UPLOADING,
    ANALYZING,
    REVIEW,
    QUEUED,
    APPLYING,
    PAUSED,
    DONE,
    CANCELLED,
    DISCARDED,
    ;

    /** A draft: private to its owner, still being uploaded, analyzed or reviewed. */
    val draft: Boolean get() = this == UPLOADING || this == ANALYZING || this == REVIEW

    /** In the server queue: waiting, being applied or paused. */
    val queued: Boolean get() = this == QUEUED || this == APPLYING || this == PAUSED

    /** In the history: applied to the end or cancelled. */
    val finished: Boolean get() = this == DONE || this == CANCELLED

    /** Whether the session is still open, a draft or in the queue: it keeps its uploaded files. */
    val open: Boolean get() = draft || queued

    /** Whether a draft in this step is discarded after its period without activity; nothing else expires. */
    val expires: Boolean get() = this == UPLOADING || this == REVIEW

    /** Whether the session can be paused: waiting or being applied. */
    val pausable: Boolean get() = this == QUEUED || this == APPLYING

    /** Whether the session can be cancelled: anywhere in the queue. */
    val cancellable: Boolean get() = queued
}
