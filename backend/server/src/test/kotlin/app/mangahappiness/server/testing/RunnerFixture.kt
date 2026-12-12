package app.mangahappiness.server.testing

import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/**
 * The real runner (`packages/extractor-runner`, built by `prepareRunnerFixture`) launched over stdio,
 * and the controlled `test.kotlin` source package (`test/kotlin-source.mjs`) stored in a backend's
 * package store, as the backend itself stores verified packages.
 */
internal object RunnerFixture {
    val projectRoot: Path = Path.of(System.getProperty("manga.project.root"))

    /**
     * `MANGA_RUNNER_COMMAND`-style launch command of the built runner, through `test/kotlin-runner.mjs`:
     * while the file [outage] exists the runner exits before its handshake, as an unavailable runner.
     */
    fun command(outage: Path): String {
        val main = projectRoot.resolve("packages/extractor-runner/dist/composition/main.js")
        check(Files.isRegularFile(main)) { "Build the runner first (prepareRunnerFixture)" }
        val wrapper = projectRoot.resolve("packages/extractor-runner/test/kotlin-runner.mjs")
        return listOf(node(), wrapper.toString(), outage.toAbsolutePath().toString(), main.toString())
            .joinToString(",", "[", "]") { "\"" + it.replace("\\", "\\\\") + "\"" }
    }

    /** The file that makes the runner of a test backend under [directory] fail to start while it exists. */
    fun outage(directory: Path): Path = directory.resolve("runner-outage")

    /** While this file exists, the runner of a test backend under [directory] announces only the levels it lists. */
    fun announcedLevels(directory: Path): Path = directory.resolve("runner-outage.levels")

    /** Backend properties that run the real runner with its runtime directory under [directory]. */
    fun properties(directory: Path): Map<String, String> =
        mapOf("manga.runner-command" to command(outage(directory)), "manga.runtime-directory" to directory.resolve("runtime").toString())

    /**
     * The manifest of `test.kotlin`; [identityMode] is its `upstreamIdentity` capability (none when null) and
     * [accepted] its `acceptedUpstreamSourceIds` (none when empty).
     */
    fun manifest(
        identityMode: String? = "offline",
        accepted: List<String> = emptyList(),
    ): String =
        """{"manifestVersion":1,"entrypoint":"index.mjs","id":"test.kotlin","name":"Kotlin consumer fixture","language":"pt-BR",""" +
            """"version":"1.0.0","capabilities":{"popular":false,"latestUpdates":false,"filters":true,"dynamicFilters":false,""" +
            """"preferences":true,"browserVerification":false,"imageUrlResolution":false""" +
            (identityMode?.let { ""","upstreamIdentity":"$it"""" } ?: "") + "}" +
            (if (accepted.isEmpty()) "" else accepted.joinToString(",", ""","acceptedUpstreamSourceIds":[""", "]") { "\"$it\"" }) + "}"

    /**
     * Stores `test.kotlin` under the package root of a backend whose business data is [dataDirectory];
     * [control] and [stats] are the files the source reads and writes (see `kotlin-source.mjs`).
     */
    fun store(
        dataDirectory: Path,
        control: Path? = null,
        stats: Path? = null,
        identityMode: String? = "offline",
        accepted: List<String> = emptyList(),
        descriptor: (SourceDescriptor) -> SourceDescriptor = { it },
    ): AvailableSource {
        val manifest = manifest(identityMode, accepted)
        val module = Files.readString(projectRoot.resolve("packages/extractor-runner/test/kotlin-source.mjs"))
        val fixture =
            """{"manifest":$manifest,"control":${json(control)},"stats":${json(stats)},""" +
                """"image":${json(projectRoot.resolve("packages/extractor-runner/test/fixtures/tall.png"))}}"""
        val files = linkedMapOf("index.mjs" to module, "fixture.json" to fixture, "sources.json" to """{"sources":[$manifest]}""")
        val digest = MessageDigest.getInstance("SHA-256")
        files.forEach { (name, text) -> digest.update((name + "\u0000" + text).toByteArray()) }
        val hash = HexFormat.of().formatHex(digest.digest())
        val directory = Files.createDirectories(dataDirectory.resolve("source-packages").resolve(hash).resolve("files"))
        files.forEach { (name, text) -> Files.writeString(directory.resolve(name), text) }
        val inventory =
            files.entries.joinToString(",") { (name, text) ->
                val bytes = text.toByteArray()
                val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
                """{"path":"$name","bytes":${bytes.size},"sha256":"$sha"}"""
            }
        Files.writeString(
            directory.parent.resolve("inventory.json"),
            """{"manifest":$manifest,"sources":[$manifest],"archiveBytes":1,"packageVersion":1,"files":[$inventory]}""",
        )
        return AvailableSource(
            descriptor(
                SourceDescriptor(
                    "test.kotlin",
                    "Kotlin consumer fixture",
                    "pt-BR",
                    "1.0.0",
                    mapOf(
                        "popular" to false,
                        "latestUpdates" to false,
                        "filters" to true,
                        "dynamicFilters" to false,
                        "preferences" to true,
                        "browserVerification" to false,
                        "imageUrlResolution" to false,
                    ),
                    upstreamIdentity = identityMode,
                    acceptedUpstreamSourceIds = accepted,
                ),
            ),
            1,
            1,
            hash,
            1,
            true,
            null,
            false,
            SourcePackageReference("""{"manifest":$manifest}"""),
        )
    }

    /**
     * Stores `test.kotlin` in [app]'s package store and records it as a ready installation (revision `injected`);
     * [nsfw] is what the installed revision declares.
     */
    fun install(
        app: TestComponents,
        dataDirectory: Path,
        control: Path? = null,
        stats: Path? = null,
        identityMode: String? = "offline",
        accepted: List<String> = emptyList(),
        nsfw: Boolean = false,
        descriptor: (SourceDescriptor) -> SourceDescriptor = { it },
    ): AvailableSource {
        val source = store(dataDirectory, control, stats, identityMode, accepted, descriptor).copy(nsfw = nsfw)
        app
            .get(SourceInstallationStore::class.java)
            .createInstallation(SourceInstallation("test.kotlin", "injected", SourceOriginKind.LOCAL_BUNDLED, null, null, source, 1))
        return source
    }

    private fun json(path: Path?): String = path?.let { "\"" + it.toAbsolutePath().toString().replace("\\", "\\\\") + "\"" } ?: "null"

    /** Absolute path of `node` from the test's PATH, so the runner's explicit environment still finds it. */
    private fun node(): String {
        val names = if (File.separatorChar == '\\') listOf("node.exe", "node.cmd") else listOf("node")
        return System
            .getenv("PATH")
            .orEmpty()
            .split(File.pathSeparatorChar)
            .filter(String::isNotBlank)
            .flatMap { directory -> names.map { Path.of(directory).resolve(it) } }
            .firstOrNull(Files::isRegularFile)
            ?.toString()
            ?: "node"
    }
}
