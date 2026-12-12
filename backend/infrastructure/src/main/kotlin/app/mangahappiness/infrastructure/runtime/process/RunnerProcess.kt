package app.mangahappiness.infrastructure.runtime.process

import java.io.InputStream
import java.io.OutputStream
import java.time.Duration

/** A started runner (or verification) process: its three pipes and its life. */
interface RunnerProcess {
    val stdout: InputStream
    val stdin: OutputStream
    val stderr: InputStream

    val isAlive: Boolean

    /** Waits up to [timeout] for the process to exit; true when it did. */
    fun waitFor(timeout: Duration): Boolean

    /** Asks the process to terminate (SIGTERM on POSIX). */
    fun destroy()

    /** Kills the process (SIGKILL on POSIX); the launcher's death signal takes Node with it. */
    fun destroyForcibly()

    /** Resident memory of the process and its descendants when the OS exposes it, else null. */
    fun residentBytes(): Long? = null

    /** Exit status once the process ended, else null (also when the platform does not report one). */
    fun exitCode(): Int? = null
}
