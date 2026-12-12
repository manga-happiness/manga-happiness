package app.mangahappiness.application.services

import app.mangahappiness.application.LogFailure
import app.mangahappiness.application.LogFeed
import app.mangahappiness.application.models.LogCursor
import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.LogOrigin
import app.mangahappiness.application.models.LogPage
import app.mangahappiness.application.models.LogQuery
import app.mangahappiness.application.models.LogRecord
import app.mangahappiness.application.models.LogSettings
import app.mangahappiness.application.stores.LogSettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class LogQueryServiceTest {
    private class RecordingFeed : LogFeed {
        var filter: LogFilter? = null
        var after: LogCursor? = null
        var limit = 0
        var resized: Long? = null

        override fun page(
            filter: LogFilter,
            after: LogCursor?,
            before: LogCursor?,
            limit: Int,
        ): LogPage {
            this.filter = filter
            this.after = after
            this.limit = limit
            return LogPage(emptyList(), LogCursor("0a", 0), null, false, null)
        }

        override fun export(
            filter: LogFilter,
            after: LogCursor?,
        ): Sequence<LogRecord> = emptySequence<LogRecord>().also { this.filter = filter }

        override fun revision(): Long = 0

        override fun resize(bytes: Long) {
            resized = bytes
        }
    }

    private class MemorySettings : LogSettingsStore {
        var value = LogSettings()

        override fun logSettings() = value

        override fun saveLogSettings(settings: LogSettings) {
            value = settings
        }
    }

    private val feed = RecordingFeed()
    private val store = MemorySettings()
    private val service = LogQueryService(feed, store)

    @Test
    fun `an empty query does not filter and uses the default page size`() {
        service.page(LogQuery(text = "  "))
        assertEquals(LogFilter(), feed.filter)
        assertEquals(LogQueryService.DEFAULT_LIMIT, feed.limit)
        assertNull(feed.after)
    }

    @Test
    fun `a full query becomes a filter and a cursor`() {
        val cursor = LogCursor("0f-a", 42)
        service.page(
            LogQuery(
                levels = listOf("error", "warn"),
                text = "Timeout",
                origins = listOf("runner"),
                context = listOf("source:pt.mangaflix", "source:pt.toonlivre", "op:op-1"),
                tags = "cdn=b  layout=webtoon",
                after = cursor.encode(),
                limit = 1000,
            ),
        )
        assertEquals(
            LogFilter(
                levels = setOf(LogLevel.ERROR, LogLevel.WARN),
                text = "Timeout",
                origins = setOf(LogOrigin.RUNNER),
                context = mapOf("source" to setOf("pt.mangaflix", "pt.toonlivre"), "op" to setOf("op-1")),
                tags = mapOf("cdn" to "b", "layout" to "webtoon"),
            ),
            feed.filter,
        )
        assertEquals(cursor, feed.after)
    }

    @Test
    fun `every malformed query is LOG_FILTER_INVALID`() {
        for (query in invalidQueries()) {
            val failure = assertThrows(LogFailure::class.java) { service.page(query) }
            assertEquals(LogFailure.FILTER_INVALID, failure.code, query.toString())
        }
    }

    @Test
    fun `an export takes the same filter and refuses a backwards cursor`() {
        service.export(LogQuery(levels = listOf("error")))
        assertEquals(setOf(LogLevel.ERROR), feed.filter?.levels)
        assertThrows(LogFailure::class.java) { service.export(LogQuery(before = LogCursor("0a", 1).encode())) }
    }

    @Test
    fun `saving a size validates the range and resizes the buffer at once`() {
        assertEquals(2, service.saveSettings(2).bufferMegabytes)
        assertEquals(2L * 1024 * 1024, feed.resized)
        assertEquals(2, store.value.bufferMegabytes)
        for (invalid in listOf(0, 65)) {
            assertEquals(LogFailure.SETTINGS_INVALID, assertThrows(LogFailure::class.java) { service.saveSettings(invalid) }.code)
        }
        assertEquals(2, store.value.bufferMegabytes)
    }

    private companion object {
        fun invalidQueries() =
            listOf(
                LogQuery(levels = listOf("fatal")),
                LogQuery(origins = listOf("flaresolverr")),
                LogQuery(text = "x".repeat(513)),
                LogQuery(tags = "cdn"),
                LogQuery(tags = "Cdn=b"),
                LogQuery(tags = "cdn=${"x".repeat(65)}"),
                LogQuery(tags = "cdn=a cdn=b"),
                LogQuery(tags = (1..9).joinToString(" ") { "k$it=v" }),
                LogQuery(context = listOf("origin:solver")),
                LogQuery(context = listOf("source")),
                LogQuery(context = listOf("source:")),
                LogQuery(limit = 0),
                LogQuery(limit = 1001),
                LogQuery(after = "not-a-cursor"),
                LogQuery(before = "not-a-cursor"),
            )
    }
}
