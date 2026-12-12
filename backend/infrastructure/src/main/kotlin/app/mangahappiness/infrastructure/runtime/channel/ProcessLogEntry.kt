package app.mangahappiness.infrastructure.runtime.channel

import app.mangahappiness.application.models.LogLevel

/**
 * One stderr record of a child process, already bounded and sanitized: a `ProcessLogLine` that
 * passed the contract, or a text line as [LogLevel.INFO] without context or tags.
 */
data class ProcessLogEntry(
    val level: LogLevel,
    val message: String,
    val context: Map<String, String> = emptyMap(),
    val tags: Map<String, String> = emptyMap(),
    val truncated: Boolean = false,
)
