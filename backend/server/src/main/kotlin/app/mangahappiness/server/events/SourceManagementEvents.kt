package app.mangahappiness.server.events

import app.mangahappiness.application.SourceManagementChanges
import java.util.concurrent.atomic.AtomicLong

/** Revision of source management (repositories, installations, operations), read by the event stream. */
class SourceManagementEvents : SourceManagementChanges {
    private val sequence = AtomicLong()

    fun revision(): Long = sequence.get()

    override fun changed() {
        sequence.incrementAndGet()
    }
}
