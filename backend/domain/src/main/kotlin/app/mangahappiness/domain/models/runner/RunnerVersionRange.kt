package app.mangahappiness.domain.models.runner

/**
 * A conjunction of comparators separated by spaces, such as `>=1.0.0 <2.0.0` or `>=143`, as the
 * backend declares its supported runner versions and a release declares its engines.
 */
class RunnerVersionRange private constructor(
    val text: String,
    private val comparators: List<Pair<String, RunnerVersion>>,
) {
    /** The lowest version the range admits, when it has a `>=` bound. */
    val minimum: RunnerVersion? get() = comparators.firstOrNull { it.first == ">=" }?.second

    fun contains(version: RunnerVersion): Boolean =
        comparators.all { (operator, bound) ->
            val difference = version.compareTo(bound)
            when (operator) {
                ">=" -> difference >= 0
                ">" -> difference > 0
                "<=" -> difference <= 0
                "<" -> difference < 0
                else -> difference == 0
            }
        }

    override fun toString(): String = text

    companion object {
        private val COMPARATOR = Regex("""^(>=|<=|>|<|=)?(.+)$""")
        private const val MAX_LENGTH = 128

        /** The range in [text], or null when a comparator is not a version. */
        fun parse(text: String): RunnerVersionRange? {
            val trimmed = text.trim()
            if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) return null
            val comparators =
                trimmed.split(Regex("\\s+")).map { token ->
                    val match = COMPARATOR.matchEntire(token) ?: return null
                    (match.groupValues[1].ifEmpty { "=" }) to (RunnerVersion.parse(match.groupValues[2]) ?: return null)
                }
            return RunnerVersionRange(trimmed, comparators)
        }
    }
}
