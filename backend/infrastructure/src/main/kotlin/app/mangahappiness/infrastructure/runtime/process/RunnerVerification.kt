package app.mangahappiness.infrastructure.runtime.process

import kotlinx.serialization.json.JsonObject

/** Outcome of a disposable `verify-package` run. */
sealed interface RunnerVerification {
    /** The revision loaded and its exports matched; [source] is the runner's public source summary. */
    data class Verified(
        val source: JsonObject,
    ) : RunnerVerification

    /** The runner refused the revision with the typed [code]. */
    data class Rejected(
        val code: String,
    ) : RunnerVerification
}
