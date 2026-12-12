package app.mangahappiness.infrastructure.runtime.channel

/**
 * Receives what a [ProcessChannel] reads. [onMessage] and [onViolation] run on the channel's
 * stdout reader thread, one at a time and in stream order. Implementations MUST NOT block: hand
 * the message to a queue, buffer or executor and return, because the reader never waits for
 * consumers and a blocked reader stalls the child on a full pipe. [onEnd] is called exactly once,
 * from the reader thread or from the thread whose write or close ended the channel.
 */
interface ProcessChannelListener {
    /** A frame whose header is valid for the current contract level. */
    fun onMessage(message: ProcessMessage)

    /**
     * A well-formed frame whose header violates the contract; the message is not used. [type] is
     * the sanitized `t`, `<missing>` or `<invalid>`.
     */
    fun onViolation(
        type: String,
        violations: List<ProcessContractViolation>,
    )

    /** The channel ended; nothing else is delivered afterwards. */
    fun onEnd(reason: ProcessChannelEndReason)
}
