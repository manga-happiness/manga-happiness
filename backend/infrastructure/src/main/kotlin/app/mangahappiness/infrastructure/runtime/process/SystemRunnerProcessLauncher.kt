package app.mangahappiness.infrastructure.runtime.process

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Starts real child processes with an environment cleared and filled only from the given map. */
class SystemRunnerProcessLauncher : RunnerProcessLauncher {
    override fun start(
        command: List<String>,
        environment: Map<String, String>,
        directory: Path,
    ): RunnerProcess {
        val builder = ProcessBuilder(command).directory(directory.toFile())
        builder.environment().clear()
        builder.environment().putAll(environment)
        return SystemRunnerProcess(builder.start())
    }

    private class SystemRunnerProcess(
        private val process: Process,
    ) : RunnerProcess {
        override val stdout: InputStream get() = process.inputStream
        override val stdin: OutputStream get() = process.outputStream
        override val stderr: InputStream get() = process.errorStream
        override val isAlive: Boolean get() = process.isAlive

        /**
         * Waits for the process and the processes it started: the command may be a launcher or a
         * version manager's shim whose child is the real Node, and that child outlives a shim that
         * is ended alone.
         */
        override fun waitFor(timeout: Duration): Boolean {
            val deadline = System.nanoTime() + timeout.toNanos()
            val tree = process.descendants().toList()
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) return false
            return tree.all { child ->
                val left = deadline - System.nanoTime()
                !child.isAlive || (left > 0 && runCatching { child.onExit().get(left, TimeUnit.NANOSECONDS) }.isSuccess)
            }
        }

        override fun destroy() {
            process.descendants().forEach { it.destroy() }
            process.destroy()
        }

        override fun exitCode(): Int? = if (process.isAlive) null else process.exitValue()

        override fun destroyForcibly() {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
        }

        /**
         * Sum of `VmRSS` in `/proc/<pid>/status` of the process (the launcher in production) and
         * its descendants (Node). `/proc/<pid>/status` stays readable for another UID; elsewhere
         * there is no `/proc` and the heartbeat value is used instead.
         */
        override fun residentBytes(): Long? {
            val proc = Path.of("/proc")
            if (!Files.isDirectory(proc)) return null
            val pids = listOf(process.pid()) + process.descendants().map { it.pid() }.toList()
            val sizes = pids.mapNotNull { rss(proc.resolve(it.toString()).resolve("status")) }
            return if (sizes.isEmpty()) null else sizes.sum()
        }

        private fun rss(status: Path): Long? =
            try {
                Files
                    .readAllLines(status)
                    .firstOrNull { it.startsWith("VmRSS:") }
                    ?.removePrefix("VmRSS:")
                    ?.trim()
                    ?.substringBefore(' ')
                    ?.toLongOrNull()
                    ?.times(KIB)
            } catch (_: IOException) {
                null
            }

        companion object {
            private const val KIB = 1024L
        }
    }
}
