package app.mangahappiness.infrastructure.logging

/**
 * How log events carry their structure through slf4j: the logger name of each process role, the
 * MDC keys of the process label and of the runtime context, and the key-value pairs of source
 * tags and of the truncation mark. Only these producers set them; the appender reads them back.
 */
object LogKeys {
    /** Logger of the runner process and of `verify-package`. */
    const val RUNNER_LOGGER = "app.mangahappiness.process.runner"

    /** Logger of the solver processes. */
    const val SOLVER_LOGGER = "app.mangahappiness.process.solver"

    /** MDC key of the process label (`runner-g3`, `solver-2`, `runner-verify`). */
    const val PROCESS = "process"

    /** MDC prefix of a runtime context key (`ctx.source`, `ctx.job`). */
    const val CONTEXT_PREFIX = "ctx."

    /** Key-value prefix of a source tag. */
    const val TAG_PREFIX = "tag."

    /** Key-value pair marking a record cut before it reached the log. */
    const val TRUNCATED = "log.truncated"
}
