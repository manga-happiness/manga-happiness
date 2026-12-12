package app.mangahappiness.domain.models.source

object SourceCodeVersion {
    private val numeric = Regex("0|[1-9][0-9]*")
    private val identifier = Regex("[0-9A-Za-z-]+")

    private data class Version(
        val core: List<String>,
        val preRelease: List<String>,
    )

    fun isValid(value: String): Boolean = parse(value) != null

    fun isNewer(
        candidate: String,
        installed: String,
    ): Boolean {
        val left = parse(candidate) ?: return false
        val right = parse(installed) ?: return false
        for ((a, b) in left.core.zip(right.core)) {
            val order = compareNumber(a, b)
            if (order != 0) return order > 0
        }
        val from = left.preRelease
        val to = right.preRelease
        if (from.isEmpty() || to.isEmpty()) return from.isEmpty() && to.isNotEmpty()
        for ((x, y) in from.zip(to)) {
            val xNumber = x.all(Char::isDigit)
            val yNumber = y.all(Char::isDigit)
            val order =
                when {
                    xNumber && yNumber -> compareNumber(x, y)
                    xNumber -> -1
                    yNumber -> 1
                    else -> x.compareTo(y)
                }
            if (order != 0) return order > 0
        }
        return from.size > to.size
    }

    private fun parse(value: String): Version? {
        if (value.length > 8192) return null
        val buildSplit = value.split('+', limit = 2)
        if (buildSplit.size == 2 && buildSplit[1].split('.').any { !identifier.matches(it) }) return null
        val version = buildSplit[0].split('-', limit = 2)
        val core = version[0].split('.')
        if (core.size != 3 || core.any { !numeric.matches(it) }) return null
        val preRelease = if (version.size == 1) emptyList() else version[1].split('.')
        if (preRelease.any { !identifier.matches(it) || (it.all(Char::isDigit) && !numeric.matches(it)) }) return null
        return Version(core, preRelease)
    }

    private fun compareNumber(
        left: String,
        right: String,
    ): Int = left.length.compareTo(right.length).takeIf { it != 0 } ?: left.compareTo(right)
}
