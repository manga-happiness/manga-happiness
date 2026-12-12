package app.mangahappiness.infrastructure.runtime.channel

/**
 * Typed failure of a channel operation. The message is the code only: it never carries payload
 * values, validator messages or the underlying exception.
 */
class ProcessChannelException(
    val code: String,
    val retryable: Boolean,
) : RuntimeException(code) {
    companion object {
        /** An outgoing message outside the contract; it was not written. Not retryable. */
        const val CONTRACT_VIOLATION = "RUNNER_CONTRACT_VIOLATION"

        /** The channel already ended or its stream failed; the operation may run in a new generation. */
        const val RUNTIME_UNAVAILABLE = "RUNTIME_UNAVAILABLE"
    }
}
