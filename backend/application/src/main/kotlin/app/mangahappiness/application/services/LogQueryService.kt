package app.mangahappiness.application.services

import app.mangahappiness.application.LogFailure
import app.mangahappiness.application.LogFeed
import app.mangahappiness.application.models.LogCursor
import app.mangahappiness.application.models.LogFields
import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.LogOrigin
import app.mangahappiness.application.models.LogPage
import app.mangahappiness.application.models.LogQuery
import app.mangahappiness.application.models.LogRecord
import app.mangahappiness.application.models.LogSettings
import app.mangahappiness.application.stores.LogSettingsStore

/**
 * The administrators' log screen: validates queries into filters and cursors before reading the
 * buffer, and keeps the buffer size, applying a saved size at once.
 */
class LogQueryService(
    private val feed: LogFeed,
    private val settings: LogSettingsStore,
) {
    fun page(query: LogQuery): LogPage {
        val limit = query.limit ?: DEFAULT_LIMIT
        if (limit !in 1..MAX_LIMIT) invalid()
        return feed.page(filter(query), query.after?.let(::cursor), query.before?.let(::cursor), limit)
    }

    fun export(query: LogQuery): Sequence<LogRecord> {
        if (query.before != null) invalid()
        return feed.export(filter(query), query.after?.let(::cursor))
    }

    fun revision(): Long = feed.revision()

    fun settings(): LogSettings = settings.logSettings()

    fun saveSettings(bufferMegabytes: Int): LogSettings {
        if (bufferMegabytes !in LogSettings.MIN_MEGABYTES..LogSettings.MAX_MEGABYTES) {
            throw LogFailure(LogFailure.SETTINGS_INVALID)
        }
        val value = LogSettings(bufferMegabytes)
        settings.saveLogSettings(value)
        feed.resize(value.bufferBytes)
        return value
    }

    /** The filter [query] describes; any malformed part is `LOG_FILTER_INVALID`. */
    fun filter(query: LogQuery): LogFilter {
        val text = query.text.orEmpty()
        val tags = query.tags.orEmpty()
        if (text.length > MAX_TEXT || tags.length > MAX_TEXT || query.context.size > MAX_CONTEXT_PAIRS) invalid()
        if (query.levels.size > LogLevel.entries.size || query.origins.size > LogOrigin.entries.size) invalid()
        val levels = query.levels.map { LogLevel.of(it.trim()) ?: invalid() }.toSet()
        val origins = query.origins.map { LogOrigin.of(it.trim()) ?: invalid() }.toSet()
        val context = linkedMapOf<String, MutableSet<String>>()
        for (pair in query.context) {
            val key = pair.substringBefore(':', "")
            val value = pair.substringAfter(':', "")
            if (key !in LogFields.CONTEXT_KEYS || !LogFields.isContextValue(value)) invalid()
            context.getOrPut(key, ::linkedSetOf) += value
        }
        val tagPairs = linkedMapOf<String, String>()
        for (pair in tags.split(' ').filter(String::isNotEmpty)) {
            val key = pair.substringBefore('=', "")
            val value = pair.substringAfter('=', "")
            if (!pair.contains('=') || !LogFields.isTagKey(key) || !LogFields.isTagValue(value)) invalid()
            val previous = tagPairs.put(key, value)
            if (previous != null && previous != value) invalid()
        }
        if (tagPairs.size > LogFields.TAGS_MAX) invalid()
        return LogFilter(levels, text.trim(), origins, context, tagPairs)
    }

    private fun cursor(text: String): LogCursor = LogCursor.decode(text) ?: invalid()

    private fun invalid(): Nothing = throw LogFailure(LogFailure.FILTER_INVALID)

    companion object {
        const val DEFAULT_LIMIT = 200
        const val MAX_LIMIT = 1000
        const val MAX_TEXT = 512
        private const val MAX_CONTEXT_PAIRS = 32
    }
}
