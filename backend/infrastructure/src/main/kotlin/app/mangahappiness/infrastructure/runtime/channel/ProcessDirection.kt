package app.mangahappiness.infrastructure.runtime.channel

/** Direction of a message in the process contract catalogue. */
enum class ProcessDirection(
    val label: String,
    val logLabel: String,
) {
    /** Written by the child process on its stdout. */
    UP("up", "incoming"),

    /** Written by the backend on the child's stdin. */
    DOWN("down", "outgoing"),
}
