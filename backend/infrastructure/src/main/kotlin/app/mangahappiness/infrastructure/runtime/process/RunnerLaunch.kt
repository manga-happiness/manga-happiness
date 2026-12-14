package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.domain.models.source.SourceCodeVersion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Command that starts the runner (and, with extra arguments, its disposable `verify-package`
 * process). Production goes through the runner launcher, which switches to the runner's own user
 * before executing Node; development replaces the whole command with `MANGA_RUNNER_COMMAND` (for
 * example `docker run -i ...` or a local `node .../main.js`). The command is never exposed by the
 * API and [toString] never prints it. As a [RunnerLaunchSource] it always answers itself.
 */
class RunnerLaunch(
    command: List<String>,
    /** True when the command came from `MANGA_RUNNER_COMMAND` instead of the bundled launcher. */
    val development: Boolean,
    private val sdkManifest: Path? = null,
) : RunnerLaunchSource {
    val command: List<String> = command.toList()

    init {
        require(this.command.isNotEmpty()) { "Runner launch command is empty" }
        require(this.command.all { it.isNotEmpty() && '\u0000' !in it }) { "Runner launch command has an invalid argument" }
    }

    /** The command followed by [arguments]. */
    fun with(arguments: List<String>): List<String> = command + arguments

    override fun next(): RunnerStart = RunnerStart(this)

    /** The SDK bundled with older releases, which do not report a version in hello. */
    fun bundledSdkVersion(): String? =
        sdkManifest?.let { path ->
            runCatching {
                Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                    val manifest = Json.parseToJsonElement(input.readNBytes(4096).decodeToString()) as JsonObject
                    (manifest["version"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(SourceCodeVersion::isValid)
                }
            }.getOrNull()
        }

    override fun toString(): String = "RunnerLaunch(development=$development)"

    /**
     * Whether this is the image's launcher and it is absent: the backend runs outside the
     * application image without `MANGA_RUNNER_COMMAND`, so no runner can ever start.
     */
    fun missingLauncher(): Boolean = !development && !Files.isRegularFile(Path.of(command.first()))

    companion object {
        /** The only environment variable that may replace the launch command. */
        const val ENVIRONMENT_VARIABLE = "MANGA_RUNNER_COMMAND"

        /** The launcher and Node of the application image, followed by the runner entry point. */
        private val PRODUCTION_PREFIX = listOf("/usr/local/bin/manga-runner-launcher", "/usr/bin/node")
        private const val SDK_MANIFEST = "node_modules/@manga-happiness/extractor-sdk/package.json"

        /** Bundled runner behind the setuid launcher of the application image. */
        val PRODUCTION =
            RunnerLaunch(
                PRODUCTION_PREFIX + "/opt/manga/runner/dist/composition/main.js",
                development = false,
                sdkManifest = Path.of("/opt/manga/runner").resolve(SDK_MANIFEST),
            )

        /** The runner of a stored release whose files are under [directory], through the same launcher and Node. */
        fun release(directory: Path): RunnerLaunch =
            RunnerLaunch(
                PRODUCTION_PREFIX +
                    directory
                        .resolve("runner/dist/composition/main.js")
                        .toAbsolutePath()
                        .normalize()
                        .toString(),
                development = false,
                sdkManifest = directory.resolve("runner").resolve(SDK_MANIFEST),
            )

        /**
         * The development command in [value] (a JSON array of strings or a whitespace-separated line), else [PRODUCTION].
         * The runner starts in its own runtime directory, so an argument naming an existing file relative to the
         * backend's working directory [base] (such as `packages/extractor-runner/dist/composition/main.js`) becomes
         * absolute; every other argument is kept as written.
         */
        fun of(
            value: String?,
            base: Path = Path.of("").toAbsolutePath(),
        ): RunnerLaunch =
            value?.takeIf(String::isNotBlank)?.let { text -> RunnerLaunch(parse(text).map { absoluteIfFile(it, base) }, true) }
                ?: PRODUCTION

        private fun absoluteIfFile(
            argument: String,
            base: Path,
        ): String {
            val path = runCatching { Path.of(argument) }.getOrNull() ?: return argument
            if (path.isAbsolute) return argument
            val resolved = base.resolve(path).normalize()
            return if (Files.isRegularFile(resolved)) resolved.toString() else argument
        }

        internal fun parse(value: String): List<String> {
            val text = value.trim()
            if (text.startsWith("[")) {
                val array =
                    runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonArray
                        ?: throw IllegalArgumentException("$ENVIRONMENT_VARIABLE is not a JSON array of strings")
                return array.map { element ->
                    (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                        ?: throw IllegalArgumentException("$ENVIRONMENT_VARIABLE is not a JSON array of strings")
                }
            }
            return text.split(Regex("\\s+")).filter(String::isNotEmpty)
        }
    }
}
