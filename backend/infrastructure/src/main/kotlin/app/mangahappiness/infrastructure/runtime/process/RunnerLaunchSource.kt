package app.mangahappiness.infrastructure.runtime.process

/**
 * Chooses the command of each runner start (the bundled runner, an activated release, or the
 * development command) and learns how that start went, so a release that fails to start can be
 * rolled back. [RunnerLaunch] itself is a source that always answers the same command.
 */
interface RunnerLaunchSource {
    /** The command of the next start. */
    fun next(): RunnerStart

    /** [start] completed its handshake. */
    fun started(start: RunnerStart) {}

    /**
     * [start] failed: before its handshake when [lived] is null, else it ended unexpectedly after
     * running [lived] milliseconds.
     */
    fun failed(
        start: RunnerStart,
        lived: Long?,
    ) {}
}
