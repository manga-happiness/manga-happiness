package app.mangahappiness.application.models

/**
 * Rules shared by every producer and reader of log records: the runtime context keys the backend
 * keeps (mirroring `LOG_CONTEXT_KEYS` of the runtime protocol) and the format of source tags.
 */
object LogFields {
    val CONTEXT_KEYS: Set<String> = linkedSetOf("source", "op", "worker", "wait", "slot", "job", "check", "intervention")
    const val CONTEXT_VALUE_MAX = 200
    const val TAGS_MAX = 8
    const val TAG_VALUE_MAX = 64
    private val TAG_KEY = Regex("[a-z][a-z0-9-]{0,31}")

    fun isTagKey(key: String): Boolean = key.matches(TAG_KEY)

    fun isTagValue(value: String): Boolean = value.length <= TAG_VALUE_MAX && value.none(Char::isISOControl)

    fun isContextValue(value: String): Boolean = value.length in 1..CONTEXT_VALUE_MAX && value.none(Char::isISOControl)
}
