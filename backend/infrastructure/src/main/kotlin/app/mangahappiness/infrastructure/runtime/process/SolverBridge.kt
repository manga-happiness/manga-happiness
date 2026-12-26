package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.infrastructure.runtime.channel.ProcessMessage
import kotlinx.serialization.json.JsonObject

/**
 * The backend side of the runner's solver bridge: `need-solver`, `need-page`, `release-solver`,
 * `open-browser`, `browser-call`, `close-browser` and `browser-decision` messages of one
 * generation. Called off the channel reader thread; [reply] writes a message to that generation's
 * runner and may block while the runner is not reading.
 */
interface SolverBridge {
    fun onMessage(
        generation: Long,
        message: ProcessMessage,
        reply: (JsonObject) -> Unit,
    )

    /** The generation ended: its slots, browsers and pending calls are released. */
    fun onGenerationEnd(generation: Long) {}

    companion object {
        /** Message types the bridge handles. */
        val TYPES = setOf("need-solver", "need-page", "release-solver", "open-browser", "browser-call", "close-browser", "browser-decision")
    }
}
