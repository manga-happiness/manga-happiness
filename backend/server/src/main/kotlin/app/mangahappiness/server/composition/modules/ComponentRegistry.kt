package app.mangahappiness.server.composition.modules

import org.slf4j.LoggerFactory

/**
 * Every component built by the modules, in construction order. [close] releases the closeable
 * ones in reverse order; components that are also resources of the business persistence are
 * left to it.
 */
class ComponentRegistry : AutoCloseable {
    private val logger = LoggerFactory.getLogger(ComponentRegistry::class.java)
    private val registered = mutableListOf<Any>()

    /** Records [component] and returns it, so modules can register while they declare. */
    fun <T : Any> add(component: T): T = component.also { registered += it }

    /** The single registered component of [type], or null when none was registered. */
    fun <T : Any> find(type: Class<T>): T? {
        val matches = registered.filter(type::isInstance).distinct()
        check(matches.size <= 1) { "Expected one component of ${type.name}, found ${matches.size}" }
        return matches.singleOrNull()?.let(type::cast)
    }

    override fun close() {
        registered
            .asReversed()
            .filterIsInstance<AutoCloseable>()
            .distinct()
            .forEach { resource ->
                try {
                    resource.close()
                } catch (failure: Exception) {
                    logger.warn("Closing {} failed: {}", resource.javaClass.simpleName, failure.toString())
                }
            }
    }
}
