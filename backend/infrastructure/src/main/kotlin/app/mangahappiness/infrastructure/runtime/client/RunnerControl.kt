package app.mangahappiness.infrastructure.runtime.client

/**
 * Fire-and-forget flow control of one generation's operations. Implementations queue the message
 * and return at once: callers include the channel reader thread and image buffer callbacks.
 */
interface RunnerControl {
    fun pause(operationId: String)

    fun resume(operationId: String)

    fun cancel(operationId: String)
}
