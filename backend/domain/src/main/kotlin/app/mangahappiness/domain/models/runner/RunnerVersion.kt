package app.mangahappiness.domain.models.runner

/**
 * A dotted numeric version with an optional SemVer pre-release, such as `1.4.0`, `1.5.0-rc.1` or a
 * Chromium build `143.0.7499.4`. Missing components compare as zero and a pre-release sorts before
 * its release, as SemVer orders them.
 */
class RunnerVersion private constructor(
    val text: String,
    private val numbers: List<Long>,
    private val prerelease: List<String>,
) : Comparable<RunnerVersion> {
    /** True for a strict `major.minor.patch[-pre]` SemVer version. */
    val semantic: Boolean get() = numbers.size == 3

    override fun compareTo(other: RunnerVersion): Int {
        for (index in 0 until maxOf(numbers.size, other.numbers.size)) {
            val difference = numbers.getOrElse(index) { 0 }.compareTo(other.numbers.getOrElse(index) { 0 })
            if (difference != 0) return difference
        }
        if (prerelease.isEmpty() ||
            other.prerelease.isEmpty()
        ) {
            return other.prerelease.size.coerceAtMost(1) - prerelease.size.coerceAtMost(1)
        }
        for (index in 0 until minOf(prerelease.size, other.prerelease.size)) {
            val left = prerelease[index]
            val right = other.prerelease[index]
            val difference =
                when {
                    left.all(Char::isDigit) && right.all(Char::isDigit) -> left.toBigInteger().compareTo(right.toBigInteger())
                    left.all(Char::isDigit) -> -1
                    right.all(Char::isDigit) -> 1
                    else -> left.compareTo(right)
                }
            if (difference != 0) return difference
        }
        return prerelease.size.compareTo(other.prerelease.size)
    }

    override fun equals(other: Any?): Boolean = other is RunnerVersion && compareTo(other) == 0

    override fun hashCode(): Int = numbers.dropLastWhile { it == 0L }.hashCode() * 31 + prerelease.hashCode()

    override fun toString(): String = text

    companion object {
        private val FORMAT = Regex("""^(0|[1-9][0-9]{0,8})(?:\.(0|[1-9][0-9]{0,8})){0,3}(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$""")
        private val SEMANTIC = Regex("""^(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})(?:-[0-9A-Za-z.-]+)?$""")
        private const val MAX_LENGTH = 64

        /** The version in [text], or null when it is not one. */
        fun parse(text: String): RunnerVersion? {
            if (text.length > MAX_LENGTH || !FORMAT.matches(text)) return null
            val core = text.substringBefore('-')
            val pre = text.substringAfter('-', "")
            return RunnerVersion(text, core.split('.').map(String::toLong), if (pre.isEmpty()) emptyList() else pre.split('.'))
        }

        /** The strict SemVer version in [text], or null. */
        fun semantic(text: String): RunnerVersion? = if (SEMANTIC.matches(text)) parse(text) else null
    }
}
