package app.mangahappiness.server.composition

/**
 * The startup banner logged right after "listening", read from the `splash.txt` resource as UTF-8.
 * The resource holds only ASCII, so consoles in any encoding show it unchanged.
 */
object StartupBanner {
    const val RESOURCE = "splash.txt"

    fun text(): String {
        val stream =
            StartupBanner::class.java.classLoader.getResourceAsStream(RESOURCE)
                ?: throw IllegalStateException("The startup banner resource $RESOURCE is missing")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
