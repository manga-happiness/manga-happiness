package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.infrastructure.runtime.channel.ProcessMessage
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Solver bridge while the backend has no solver processes: every slot request fails with the
 * retryable `CHALLENGE_SOLVER_UNAVAILABLE`, every browser is reported lost and every browser call
 * fails. Releases and decisions need no answer.
 */
class UnavailableSolverBridge : SolverBridge {
    override fun onMessage(
        generation: Long,
        message: ProcessMessage,
        reply: (JsonObject) -> Unit,
    ) {
        val header = message.header
        when (message.type) {
            "need-solver" -> {
                reply(
                    buildJsonObject {
                        put("t", "solver-failed")
                        put("request", field(header, "request"))
                        put("error", error("CHALLENGE_SOLVER_UNAVAILABLE", "Challenge solver is unavailable"))
                    },
                )
            }

            "open-browser", "close-browser" -> {
                reply(
                    buildJsonObject {
                        put("t", "browser-closed")
                        put("browser", field(header, "browser"))
                        put("delivery", JsonNull)
                        put("lost", true)
                    },
                )
            }

            "browser-call" -> {
                reply(
                    buildJsonObject {
                        put("t", "browser-error")
                        put("call", field(header, "call"))
                        put("error", error("BROWSER_LOST", "Browser is unavailable"))
                    },
                )
            }

            // `release-solver` and `browser-decision` need no answer.
            else -> {}
        }
    }

    private fun field(
        header: JsonObject,
        name: String,
    ): String = (header[name] as JsonPrimitive).content

    private fun error(
        code: String,
        message: String,
    ) = buildJsonObject {
        put("code", code)
        put("message", message)
        put("retryable", true)
    }
}
