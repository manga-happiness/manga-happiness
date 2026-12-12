package app.mangahappiness.server.events

import app.mangahappiness.application.BackupChanges
import java.util.concurrent.atomic.AtomicLong

/** Revision of backups, their schedule and the restore session, read by the event stream. */
class BackupEvents : BackupChanges {
    private val sequence = AtomicLong()

    fun revision(): Long = sequence.get()

    override fun changed() {
        sequence.incrementAndGet()
    }
}
