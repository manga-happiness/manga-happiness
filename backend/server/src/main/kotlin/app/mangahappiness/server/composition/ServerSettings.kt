package app.mangahappiness.server.composition

import io.ktor.server.config.ApplicationConfig
import io.ktor.server.config.yaml.YamlConfig

/**
 * The backend configuration: `application.yaml`, whose values name their environment variables,
 * under explicit overrides (command-line `--key=value` arguments, or the properties of a test).
 * Keys keep the dotted `manga.*` names. A missing required value fails startup with the key only.
 */
class ServerSettings(
    private val overrides: Map<String, String> = emptyMap(),
    private val yaml: ApplicationConfig? = YamlConfig(null),
) {
    fun string(
        key: String,
        default: String,
    ): String = value(key) ?: default

    fun required(key: String): String = value(key)?.takeIf(String::isNotBlank) ?: error("Missing configuration value $key")

    fun int(
        key: String,
        default: Int,
    ): Int = value(key)?.let { it.trim().toIntOrNull() ?: error("Configuration value $key is not an integer") } ?: default

    fun long(
        key: String,
        default: Long,
    ): Long = value(key)?.let { it.trim().toLongOrNull() ?: error("Configuration value $key is not an integer") } ?: default

    fun boolean(
        key: String,
        default: Boolean,
    ): Boolean =
        when (value(key)?.trim()?.lowercase()) {
            null -> default
            "true" -> true
            "false" -> false
            else -> error("Configuration value $key is not a boolean")
        }

    /** Comma-separated values, blanks dropped. */
    fun list(
        key: String,
        default: List<String>,
    ): List<String> = value(key)?.split(',')?.map(String::trim)?.filter(String::isNotEmpty) ?: default

    /** The overrides whose keys start with [prefix], keyed by the rest of the key. */
    fun prefixed(prefix: String): Map<String, String> =
        overrides.filterKeys { it.startsWith(prefix) && it.length > prefix.length }.mapKeys { it.key.removePrefix(prefix) }

    /** A copy with [values] taking precedence over every other source. */
    fun with(values: Map<String, String>): ServerSettings = ServerSettings(overrides + values, yaml)

    private fun value(key: String): String? = overrides[key] ?: yaml?.propertyOrNull(key)?.getString()

    companion object {
        /** Settings with the `--key=value` command-line [arguments] as overrides. */
        fun fromArguments(arguments: Array<String>): ServerSettings =
            ServerSettings(
                arguments
                    .filter { it.startsWith("--") && '=' in it }
                    .associate { it.removePrefix("--").substringBefore('=') to it.substringAfter('=') },
            )
    }
}
