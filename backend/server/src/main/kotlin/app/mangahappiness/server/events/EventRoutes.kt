package app.mangahappiness.server.events

import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.server.http.ApiJson
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.rawHeader
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.encodeManagementSnapshot
import io.ktor.http.HttpHeaders
import io.ktor.http.content.OutgoingContent
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/**
 * The application event stream. Each event has a minimum role ([EVENT_ROLES]): library changes
 * reach every user, queue, intervention, source and chapter import changes only curators and
 * administrators (an import notice carries only the import revision, sent on every (re)connection),
 * backup, log and chapter maintenance notices only administrators. A log notice carries only the
 * buffer revision, at most once per tick however many records arrive; screens fetch the records
 * themselves. A chapter maintenance notice likewise carries only the maintenance revision (the runs
 * of every kind and the chapter in progress), sent on every (re)connection and then at most once per
 * tick whenever it changes. A library update error notice, for curators and administrators, carries only
 * the revision of the works with a failed chapter check and of the runs that change them. The
 * session is checked again on keepalive; once it ends or the user is disabled a `session` event is
 * sent and the stream closes. A role change applies from that check on. The stream ends after
 * [STREAM_MILLIS], and the browser reconnects with a new snapshot.
 */
fun Route.eventRoutes() {
    val components = application.components
    val sessionCheckSeconds = components.settings.int("manga.events-session-check-seconds", 15)
    get("/api/events") {
        val cursor = call.request.headers["Last-Event-ID"]
        require(cursor == null || cursor.toLongOrNull()?.let { it >= 0 } == true)
        val session = call.session()
        call.rawHeader(HttpHeaders.ContentType, "text/event-stream")
        call.respond(
            object : OutgoingContent.WriteChannelContent() {
                override suspend fun writeTo(channel: ByteWriteChannel) {
                    withTimeoutOrNull(STREAM_MILLIS) { stream(channel) }
                }

                private suspend fun stream(channel: ByteWriteChannel) {
                    var role = session.user.role
                    var revision = -1L
                    var sourceRevision = -1L
                    var backupRevision = components.backups.changes.revision()
                    var libraryRevision = components.library.changes.revision()
                    var observedQueue = -1L
                    var downloadedRevision = -1L
                    var readingRevision = -1L
                    var historyRevision = -1L
                    var updatesRevision = -1L
                    var statusRevision = 0L
                    // Each (re)connection sends the current log revision, so open screens notice a restart.
                    var logsRevision = -1L
                    // Likewise for the chapter maintenance, so an open "Manutenção" tab reloads the runs.
                    var maintenanceRevision = -1L
                    // Likewise for the chapter imports, so an open queue reloads after a reconnection.
                    var importsRevision = -1L
                    // Likewise for the works with a failed chapter check, so the counter and the page reload.
                    var updateErrorsRevision = -1L
                    var idleTicks = 0
                    var sessionTicks = 0
                    // The headers go out at once, before the first event, but only once the revisions above are
                    // taken: a client that sees the stream open never misses a change made after that.
                    channel.flush()
                    val allowed = { name: String -> role.includes(EVENT_ROLES.getValue(name)) }

                    suspend fun send(event: StreamEvent) {
                        channel.writeStringUtf8(event.wire())
                        channel.flush()
                    }
                    while (!channel.isClosedForWrite) {
                        if (++sessionTicks >= sessionCheckSeconds) {
                            sessionTicks = 0
                            val user = withContext(components.blocking) { components.accounts.authentication.current(session.tokenHash) }
                            if (user == null) {
                                send(StreamEvent(ApiJson.encodeToString(SessionEvent.serializer(), SessionEvent("ended")), "session"))
                                return
                            }
                            role = user.role
                        }
                        var sent = false
                        val current = withContext(components.blocking) { components.library.management.cursor() }
                        if (allowed("snapshot") && current != revision) {
                            val snapshot = withContext(components.blocking) { components.library.management.snapshot() }
                            send(StreamEvent(encodeManagementSnapshot(snapshot), "snapshot", snapshot.cursor.toString()))
                            revision = snapshot.cursor
                            sent = true
                        }
                        val currentSources = components.sources.changes.revision()
                        if (allowed("source-management") && currentSources != sourceRevision) {
                            send(
                                StreamEvent(
                                    ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(currentSources)),
                                    "source-management",
                                ),
                            )
                            sourceRevision = currentSources
                        }
                        val currentBackups = components.backups.changes.revision()
                        if (allowed("backup") && currentBackups != backupRevision) {
                            send(StreamEvent(ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(currentBackups)), "backup"))
                            backupRevision = currentBackups
                            sent = true
                        }
                        val currentLogs = components.logs.service.revision()
                        if (allowed("logs") && currentLogs != logsRevision) {
                            send(StreamEvent(ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(currentLogs)), "logs"))
                            logsRevision = currentLogs
                            sent = true
                        }
                        if (allowed("chapter-maintenance")) {
                            val currentMaintenance =
                                withContext(components.blocking) { components.chapterMaintenance.administration.revision() }
                            if (currentMaintenance != maintenanceRevision) {
                                send(
                                    StreamEvent(
                                        ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(currentMaintenance)),
                                        "chapter-maintenance",
                                    ),
                                )
                                maintenanceRevision = currentMaintenance
                                sent = true
                            }
                        }
                        val currentImports = components.imports.changes.revision()
                        if (allowed("imports") && currentImports != importsRevision) {
                            send(StreamEvent(ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(currentImports)), "imports"))
                            importsRevision = currentImports
                            sent = true
                        }
                        val currentErrors = components.library.updateErrorChanges.revision()
                        if (allowed("library-update-errors") && currentErrors != updateErrorsRevision) {
                            send(
                                StreamEvent(
                                    ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(currentErrors)),
                                    "library-update-errors",
                                ),
                            )
                            updateErrorsRevision = currentErrors
                            sent = true
                        }
                        val currentLibrary = components.library.changes.revision()
                        val local =
                            if (observedQueue != current) {
                                observedQueue = current
                                withContext(components.blocking) { components.library.management.downloadedCursor() }
                            } else {
                                downloadedRevision
                            }
                        val reading = components.reading.statusChanges.revision(session.user.id)
                        val statusChanged = local != downloadedRevision || reading != readingRevision || currentLibrary != libraryRevision
                        if (allowed("chapter-status") && statusChanged) {
                            send(
                                StreamEvent(
                                    ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(++statusRevision)),
                                    "chapter-status",
                                ),
                            )
                            downloadedRevision = local
                            readingRevision = reading
                            sent = true
                        }
                        if (allowed("library") && currentLibrary != libraryRevision) {
                            send(StreamEvent(ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(currentLibrary)), "library"))
                            libraryRevision = currentLibrary
                            sent = true
                        }
                        val history = components.reading.historyChanges.revision(session.user.id)
                        if (allowed("reading-history") && history != historyRevision) {
                            send(StreamEvent(ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(history)), "reading-history"))
                            historyRevision = history
                            sent = true
                        }
                        val updates = components.library.updateChanges.revision(session.user.id)
                        if (allowed("updates") && updates != updatesRevision) {
                            send(StreamEvent(ApiJson.encodeToString(RevisionEvent.serializer(), RevisionEvent(updates)), "updates"))
                            updatesRevision = updates
                            sent = true
                        }
                        if (sent) {
                            idleTicks = 0
                        } else if (++idleTicks >= KEEPALIVE_TICKS) {
                            send(StreamEvent(comment = "keepalive"))
                            idleTicks = 0
                        }
                        delay(TICK_MILLIS)
                    }
                }
            },
        )
    }
}

/** Minimum role of every event the stream emits. */
val EVENT_ROLES =
    mapOf(
        "snapshot" to UserRole.CURATOR,
        "source-management" to UserRole.CURATOR,
        "imports" to UserRole.CURATOR,
        "library-update-errors" to UserRole.CURATOR,
        "library" to UserRole.READER,
        "chapter-status" to UserRole.READER,
        "reading-history" to UserRole.READER,
        "updates" to UserRole.READER,
        "session" to UserRole.READER,
        "backup" to UserRole.ADMIN,
        "logs" to UserRole.ADMIN,
        "chapter-maintenance" to UserRole.ADMIN,
    )

private const val TICK_MILLIS = 1_000L
private const val KEEPALIVE_TICKS = 15
private const val STREAM_MILLIS = 30L * 60 * 1000

@Serializable
private data class RevisionEvent(
    val revision: Long,
)

@Serializable
private data class SessionEvent(
    val state: String,
)

/** One event of the stream, written as the previous server wrote it: `field:value` lines and a blank line. */
private class StreamEvent(
    val data: String? = null,
    val event: String? = null,
    val id: String? = null,
    val comment: String? = null,
) {
    fun wire(): String =
        buildString {
            comment?.let { append(':').append(it).append('\n') }
            event?.let { append("event:").append(it).append('\n') }
            id?.let { append("id:").append(it).append('\n') }
            data?.lines()?.forEach { append("data:").append(it).append('\n') }
            append('\n')
        }
}
