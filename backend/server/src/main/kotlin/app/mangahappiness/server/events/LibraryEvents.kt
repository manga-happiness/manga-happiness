package app.mangahappiness.server.events

import app.mangahappiness.server.http.applicationPath
import app.mangahappiness.server.http.components
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.request.httpMethod
import java.util.concurrent.atomic.AtomicLong

/**
 * Revision of the shared library, advanced after every successful library write (add, remove,
 * refresh, migration), so every connected user — readers included — can reload the library.
 */
class LibraryEvents {
    private val sequence = AtomicLong()

    fun revision(): Long = sequence.get()

    fun changed() {
        sequence.incrementAndGet()
    }

    companion object {
        private val READS = setOf("GET", "HEAD", "OPTIONS")

        /** Advances the revision once a library write under `/api/library/` answered with success. */
        val plugin =
            createApplicationPlugin("LibraryEvents") {
                val events = application.components.library.changes
                on(ResponseSent) { call ->
                    val path = call.applicationPath()
                    val status = call.response.status()?.value ?: return@on
                    if (call.request.httpMethod.value !in READS && path.startsWith("/api/library/") &&
                        "/migration/search" !in path && status in 200..299
                    ) {
                        events.changed()
                    }
                }
            }
    }
}
