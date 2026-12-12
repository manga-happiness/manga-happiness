package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.WorkLog
import java.util.Collections

/** A [WorkLog] for tests that keeps its lines as `<LEVEL> <message>`, in order, and ignores the context. */
internal class RecordingWorkLog : WorkLog {
    val lines: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override fun <T> within(
        context: Map<String, String>,
        block: () -> T,
    ): T = block()

    override fun warn(message: String) {
        lines += "WARN $message"
    }

    override fun info(message: String) {
        lines += "INFO $message"
    }
}
