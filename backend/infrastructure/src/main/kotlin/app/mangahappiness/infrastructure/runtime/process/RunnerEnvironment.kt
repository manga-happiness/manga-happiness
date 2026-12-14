package app.mangahappiness.infrastructure.runtime.process

import java.nio.file.Path

/**
 * The complete environment of runner and verification processes, built only from the explicit list
 * below: never inherited, so `MANGA_SECRETS_KEY`, JVM options and any other backend variable never
 * reach source code. Host values are copied only for the names listed here.
 */
object RunnerEnvironment {
    /** Fixed Node options of every runner process. */
    const val NODE_OPTIONS = "--max-old-space-size=1024"

    /** Runner-specific variable naming its runtime directory (sessions and browser profiles). */
    const val RUNTIME_DIRECTORY = "MANGA_RUNTIME_DIRECTORY"

    /**
     * Module URL of the image's Playwright, set for a downloaded release: its files live outside
     * `/opt/manga`, so the solver cannot find Playwright by module resolution.
     */
    const val PLAYWRIGHT_ENTRY = "MANGA_PLAYWRIGHT_ENTRY"

    /** Module URL of the image's impit, the network client of sources, set for a downloaded release likewise. */
    const val IMPIT_ENTRY = "MANGA_IMPIT_ENTRY"

    /** Opts in to the SDK version in hello. Older backends validate hello against a closed schema. */
    const val REPORT_SDK_VERSION = "MANGA_REPORT_SDK_VERSION"

    /** Names a [RunnerStart] may add to the environment. */
    val START_VARIABLES = setOf(PLAYWRIGHT_ENTRY, IMPIT_ENTRY, REPORT_SDK_VERSION)

    private const val DEFAULT_PATH = "/usr/local/bin:/usr/bin:/bin"

    /** Variables Node needs on Windows during development, copied from the host when present. */
    private val WINDOWS = listOf("SystemRoot", "SYSTEMDRIVE", "TEMP", "TMP", "PATHEXT", "USERPROFILE", "APPDATA", "LOCALAPPDATA")

    /** Browser location of the image (`/opt/manga/ms-playwright`), passed through when set; the solver needs it. */
    private val PASS_THROUGH = listOf("PLAYWRIGHT_BROWSERS_PATH")

    /** Variables a development command such as `docker run -i` may need, copied only in development. */
    private val DEVELOPMENT = listOf("DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_CONFIG", "DOCKER_CERT_PATH", "DOCKER_TLS_VERIFY")

    fun build(
        runtimeDirectory: Path,
        development: Boolean,
        host: Map<String, String> = System.getenv(),
        windows: Boolean = System.getProperty("os.name").startsWith("Windows"),
        start: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        require(start.keys.all { it in START_VARIABLES }) { "Undeclared runner start variable" }
        val directory = runtimeDirectory.toAbsolutePath().normalize().toString()
        val environment = linkedMapOf<String, String>()
        environment["PATH"] = hostValue(host, "PATH") ?: DEFAULT_PATH
        environment["HOME"] = directory
        environment["TZ"] = host["TZ"]?.takeIf(String::isNotBlank) ?: "UTC"
        environment["LANG"] = host["LANG"]?.takeIf(String::isNotBlank) ?: "C.UTF-8"
        environment["NODE_OPTIONS"] = NODE_OPTIONS
        environment[RUNTIME_DIRECTORY] = directory
        environment.putAll(start)
        PASS_THROUGH.forEach { name -> host[name]?.takeIf(String::isNotBlank)?.let { environment[name] = it } }
        if (windows) WINDOWS.forEach { name -> hostValue(host, name)?.let { environment[name] = it } }
        if (development) DEVELOPMENT.forEach { name -> host[name]?.let { environment[name] = it } }
        check(environment.keys.none { it == "MANGA_SECRETS_KEY" })
        return environment
    }

    /** A host value by name, case-insensitively as Windows names are. */
    private fun hostValue(
        host: Map<String, String>,
        name: String,
    ): String? = host[name] ?: host.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}
