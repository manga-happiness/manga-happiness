package app.mangahappiness.server.testing

import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Ends a helper process a test started, with every process it started in turn. `node` may be a
 * version manager's shim that runs the real Node as its child; killing only the shim leaves that
 * child running, holding the test's pipes and files.
 */
internal object TestProcesses {
    /** Sends [goodbye] (when given) to [process], waits up to [grace] for the whole tree, then kills what is left. */
    fun stop(
        process: Process,
        goodbye: String? = null,
        grace: Duration = Duration.ofSeconds(5),
    ) {
        val tree = process.descendants().toList() + process.toHandle()
        if (goodbye != null) {
            runCatching {
                process.outputStream.write(goodbye.toByteArray())
                process.outputStream.flush()
            }
        }
        val deadline = System.nanoTime() + grace.toNanos()
        for (handle in tree) {
            val left = deadline - System.nanoTime()
            if (left > 0) runCatching { handle.onExit().get(left, TimeUnit.NANOSECONDS) }
        }
        tree.filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly)
        tree.forEach { runCatching { it.onExit().get(5, TimeUnit.SECONDS) } }
    }
}
