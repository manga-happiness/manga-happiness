package app.mangahappiness.infrastructure.runtime.channel

/** One schema failure: where in the header (JSON pointer) and which keyword failed; never a value. */
data class ProcessContractViolation(
    val pointer: String,
    val keyword: String,
)
