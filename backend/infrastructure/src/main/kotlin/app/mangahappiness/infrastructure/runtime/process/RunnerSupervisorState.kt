package app.mangahappiness.infrastructure.runtime.process

/** Life of the runner process as the supervisor drives it. */
enum class RunnerSupervisorState {
    /** No process; the next need starts one. */
    STOPPED,

    /** A process was launched and its handshake is in progress. */
    STARTING,

    /** The handshake completed; operations are accepted. */
    READY,

    /** An orderly stop is in progress (idle, recycle or restart). */
    DRAINING,

    /** The last start or generation failed; the next start waits until the backoff elapses. */
    BACKOFF,
}
