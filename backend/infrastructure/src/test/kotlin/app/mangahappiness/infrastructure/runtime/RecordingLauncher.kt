package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.infrastructure.runtime.process.RunnerProcess
import app.mangahappiness.infrastructure.runtime.process.RunnerProcessLauncher
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** Copies every byte a child process writes to its stdout (the frames the JVM reads). */
internal class RecordingLauncher(
    private val delegate: RunnerProcessLauncher,
) : RunnerProcessLauncher {
    val commands = CopyOnWriteArrayList<List<String>>()
    private val captured = ByteArrayOutputStream()

    fun text(): String = synchronized(captured) { captured.toByteArray().toString(Charsets.ISO_8859_1) }

    override fun start(
        command: List<String>,
        environment: Map<String, String>,
        directory: Path,
    ): RunnerProcess {
        commands += command
        val process = delegate.start(command, environment, directory)
        val tee =
            object : FilterInputStream(process.stdout) {
                override fun read(): Int = super.read().also { if (it >= 0) synchronized(captured) { captured.write(it) } }

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int =
                    super.read(buffer, offset, length).also {
                        if (it > 0) synchronized(captured) { captured.write(buffer, offset, it) }
                    }
            }
        return object : RunnerProcess by process {
            override val stdout: InputStream = tee
        }
    }
}
