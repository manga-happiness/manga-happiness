package app.mangahappiness.application

import app.mangahappiness.application.models.RunnerLeaseKind

/**
 * Keeps the private source runner process alive for work that needs it between operations. The
 * runner starts on demand when an operation is sent and stops after an idle period without leases,
 * operations or open interventions (which the runner side tracks by itself). A lease is identified
 * by its [RunnerLeaseKind] and key; holding it again replaces its expiry.
 */
interface RunnerLeases {
    /** Holds the runner until [release], or until [expiresAt] (epoch milliseconds) when given. */
    fun hold(
        kind: RunnerLeaseKind,
        key: String,
        expiresAt: Long? = null,
    )

    fun release(
        kind: RunnerLeaseKind,
        key: String,
    )

    /** Starts the runner in the background when it is stopped, before a user request needs it. */
    fun prewarm()

    companion object {
        /** No runner process to keep alive (tests and compositions without a supervisor). */
        val NONE: RunnerLeases =
            object : RunnerLeases {
                override fun hold(
                    kind: RunnerLeaseKind,
                    key: String,
                    expiresAt: Long?,
                ) = Unit

                override fun release(
                    kind: RunnerLeaseKind,
                    key: String,
                ) = Unit

                override fun prewarm() = Unit
            }
    }
}
