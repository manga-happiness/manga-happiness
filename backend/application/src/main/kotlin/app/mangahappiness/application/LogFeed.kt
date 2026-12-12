package app.mangahappiness.application

import app.mangahappiness.application.models.LogCursor
import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogPage
import app.mangahappiness.application.models.LogRecord

/** The recent log records of every origin, kept in a bounded memory buffer of this process. */
interface LogFeed {
    /**
     * The records matching [filter]: after [after] in arrival order, the newest before [before] (and
     * after [after] when both are given, such as a clearing mark), or the newest ones without a
     * cursor; at most [limit]. A cursor of another start, ahead of the buffer or already evicted
     * answers the newest records with its gap.
     */
    fun page(
        filter: LogFilter,
        after: LogCursor?,
        before: LogCursor?,
        limit: Int,
    ): LogPage

    /**
     * Every record matching [filter] after [after] (all of them without it), read lazily in short
     * blocks of the buffer; records evicted while reading are skipped.
     */
    fun export(
        filter: LogFilter,
        after: LogCursor?,
    ): Sequence<LogRecord>

    /** Changes whenever a record arrives. */
    fun revision(): Long

    /** Applies a new size, evicting the oldest records that no longer fit. */
    fun resize(bytes: Long)
}
