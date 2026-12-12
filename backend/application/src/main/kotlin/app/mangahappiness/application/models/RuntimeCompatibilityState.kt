package app.mangahappiness.application.models

/** Whether the runner can serve this application. */
enum class RuntimeCompatibilityState {
    /** The running runner agreed on a contract level in its handshake. */
    COMPATIBLE,

    /** The runner is stopped (idle or not started yet); installations stay ready and it starts on demand. */
    STOPPED,

    /** The runner is another version: no common contract level or a handshake outside the contract. */
    INCOMPATIBLE,

    /** The runner process could not start or complete its handshake; nothing is known about its version. */
    UNAVAILABLE,
}
