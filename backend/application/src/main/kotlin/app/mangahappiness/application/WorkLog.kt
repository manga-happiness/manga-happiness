package app.mangahappiness.application

/**
 * The backend log of background work. [within] attaches runtime context (`source`, `job`,
 * `check`) to every record written while [block] runs on the calling thread and restores the
 * previous context afterwards, so it never leaks into the next task of a pooled thread.
 */
interface WorkLog {
    fun <T> within(
        context: Map<String, String>,
        block: () -> T,
    ): T

    /** A warning in the current context, without credentials, URLs or upstream text. */
    fun warn(message: String)

    /** An information record in the current context, under the same rules as [warn]. */
    fun info(message: String)

    companion object {
        /** No log (tests and compositions that do not need one). */
        val NONE: WorkLog =
            object : WorkLog {
                override fun <T> within(
                    context: Map<String, String>,
                    block: () -> T,
                ): T = block()

                override fun warn(message: String) = Unit

                override fun info(message: String) = Unit
            }
    }
}
