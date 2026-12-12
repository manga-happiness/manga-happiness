package app.mangahappiness.application.models

import app.mangahappiness.domain.models.tracker.TrackerConnection

/** A connection with its decrypted credential, which never leaves the server. */
class StoredTrackerConnection(
    val info: TrackerConnection,
    val credentials: TrackerCredentials,
) {
    override fun toString(): String = "StoredTrackerConnection(${info.id})"
}
