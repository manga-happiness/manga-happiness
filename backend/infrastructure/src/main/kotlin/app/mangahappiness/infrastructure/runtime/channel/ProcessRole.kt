package app.mangahappiness.infrastructure.runtime.channel

/** Kind of child process at the other end of a channel, as named by the process contract. */
enum class ProcessRole(
    val label: String,
) {
    RUNNER("runner"),
    SOLVER("solver"),
}
