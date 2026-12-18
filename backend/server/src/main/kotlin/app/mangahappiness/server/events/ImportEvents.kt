package app.mangahappiness.server.events

import java.util.concurrent.atomic.AtomicLong

/**
 * Revision of the chapter imports (the queue, the history and the drafts), advanced after every
 * change; the event stream tells curators and administrators, and each tab fetches the lists itself.
 */
class ImportEvents {
    private val sequence = AtomicLong()

    fun revision(): Long = sequence.get()

    fun changed() {
        sequence.incrementAndGet()
    }
}
