package app.mangahappiness.server.routes.logs

import app.mangahappiness.application.LogFailure
import app.mangahappiness.application.models.LogPage
import app.mangahappiness.application.models.LogQuery
import app.mangahappiness.application.models.LogRecord
import app.mangahappiness.server.http.ApiError
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.queryList
import app.mangahappiness.server.http.rawHeader
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * The administrators' log screen: pages of the in-memory buffer with server-side filters and
 * opaque cursors, the export of every matching record as a text file streamed in blocks (the
 * client leaving cancels it), and the buffer size. Every answer is `no-store`.
 */
fun Route.logRoutes() {
    val logs = application.components.logs.service
    val dispatcher = application.components.blocking

    get("/api/logs") {
        val query = call.logQuery()
        call.respondFresh(LogPageView.of(call.blocking { logs.page(query) }))
    }
    get("/api/logs/export") {
        val query = call.logQuery()
        // Validates before the response starts; records are read lazily while writing.
        val records = call.blocking { logs.export(query) }.iterator()
        val name = "manga-happiness-logs-${FILE_TIME.format(Instant.now())}.log"
        call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
        call.response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"$name\"")
        call.rawHeader(HttpHeaders.ContentType, "text/plain; charset=utf-8")
        call.respond(
            object : OutgoingContent.WriteChannelContent() {
                override suspend fun writeTo(channel: ByteWriteChannel) {
                    while (true) {
                        val block =
                            withContext(dispatcher) {
                                buildString {
                                    var count = 0
                                    while (count++ < EXPORT_BLOCK && records.hasNext()) append(exportLine(records.next()))
                                }
                            }
                        if (block.isEmpty()) break
                        channel.writeStringUtf8(block)
                        channel.flush()
                    }
                }
            },
        )
    }
    route("/api/settings/logs") {
        get { call.respondFresh(LogSettingsView(call.blocking { logs.settings() }.bufferMegabytes)) }
        put {
            val body = call.receiveJson<LogSettingsRequest>()
            val saved = call.blocking { logs.saveSettings(body.bufferMegabytes ?: throw LogFailure(LogFailure.SETTINGS_INVALID)) }
            call.respondFresh(LogSettingsView(saved.bufferMegabytes))
        }
    }
}

/** Malformed filters and sizes out of range are validation errors (`422`). */
fun StatusPagesConfig.logErrors() {
    exception<LogFailure> { call, error ->
        ApiErrors.respond(call, HttpStatusCode.UnprocessableEntity, ApiError(error.code), CacheControls.NO_STORE)
    }
}

private const val EXPORT_BLOCK = 256
private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss'Z'").withZone(ZoneOffset.UTC)

private fun ApplicationCall.logQuery(): LogQuery =
    LogQuery(
        levels = queryList("levels"),
        text = query("text"),
        origins = queryList("origin"),
        context = request.queryParameters.getAll("ctx").orEmpty(),
        tags = query("tags"),
        after = query("after"),
        before = query("before"),
        limit = query("limit")?.let { it.trim().toIntOrNull() ?: throw LogFailure(LogFailure.FILTER_INVALID) },
    )

/** One record of the export: a header line, then continuation and stack lines indented. */
private fun exportLine(record: LogRecord): String =
    buildString {
        append(Instant.ofEpochMilli(record.at)).append(' ')
        append(record.level.name.padEnd(5)).append(' ')
        append(record.origin.id)
        record.label?.let { append(" [").append(it).append(']') }
        append(' ').append(record.logger)
        if (record.context.isNotEmpty()) {
            append(
                " {",
            ).append(record.context.entries.joinToString(" ") { "${it.key}=${it.value}" }).append('}')
        }
        if (record.tags.isNotEmpty()) append(" [").append(record.tags.entries.joinToString(" ") { "${it.key}=${it.value}" }).append(']')
        if (record.truncated) append(" (truncated)")
        append(" : ")
        record.message.lines().forEachIndexed { index, line ->
            if (index > 0) append("\n    ")
            append(line)
        }
        append('\n')
        record.stack
            ?.trimEnd()
            ?.lines()
            ?.forEach { append("    ").append(it).append('\n') }
    }

@Serializable
private data class LogRecordView(
    val id: String,
    val at: Long,
    val level: String,
    val origin: String,
    val label: String? = null,
    val logger: String,
    val message: String,
    val stack: String? = null,
    val context: Map<String, String>,
    val tags: Map<String, String>,
    val truncated: Boolean,
)

@Serializable
private data class LogPageView(
    val records: List<LogRecordView>,
    val cursor: String,
    val olderCursor: String? = null,
    val hasOlder: Boolean,
    val gap: String? = null,
) {
    companion object {
        fun of(page: LogPage) =
            LogPageView(
                records =
                    page.records.map {
                        LogRecordView(
                            id = page.cursor.copy(sequence = it.sequence).encode(),
                            at = it.at,
                            level = it.level.id,
                            origin = it.origin.id,
                            label = it.label,
                            logger = it.logger,
                            message = it.message,
                            stack = it.stack,
                            context = it.context,
                            tags = it.tags,
                            truncated = it.truncated,
                        )
                    },
                cursor = page.cursor.encode(),
                olderCursor = page.olderCursor?.encode(),
                hasOlder = page.hasOlder,
                gap = page.gap?.id,
            )
    }
}

@Serializable
private data class LogSettingsView(
    val bufferMegabytes: Int,
)

@Serializable
private data class LogSettingsRequest(
    val bufferMegabytes: Int? = null,
)
