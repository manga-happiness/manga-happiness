package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.RunnerScheduledNeeds
import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.infrastructure.distribution.FileSourcePackageStore
import app.mangahappiness.infrastructure.distribution.HttpSourceRepositoryDistribution
import app.mangahappiness.infrastructure.distribution.MemoryRepositoryHeaderStore
import app.mangahappiness.infrastructure.distribution.PackageArchiveStaging
import app.mangahappiness.infrastructure.runtime.client.RunnerClient
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import app.mangahappiness.infrastructure.runtime.images.ImageBufferSettings
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffers
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowStore
import app.mangahappiness.infrastructure.runtime.process.RunnerLaunch
import app.mangahappiness.infrastructure.runtime.process.RunnerPackageVerifier
import app.mangahappiness.infrastructure.runtime.process.RunnerProcessLauncher
import app.mangahappiness.infrastructure.runtime.process.RunnerProcessSettings
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.infrastructure.runtime.process.SystemRunnerProcessLauncher
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/**
 * The runtime adapters wired over the real runner (`packages/extractor-runner/dist`, built by
 * `prepareRunnerFixture`) with the `test.kotlin` source package of `test/kotlin-source.mjs`
 * stored under [directory], as the backend composes them.
 */
internal class RunnerHarness(
    private val directory: Path,
    val installations: SourceInstallationStore,
    preferences: SettingsStore? = null,
    launcher: RunnerProcessLauncher = SystemRunnerProcessLauncher(),
    settings: () -> RunnerProcessSettings = { RunnerProcessSettings() },
    scheduledNeeds: RunnerScheduledNeeds = RunnerScheduledNeeds { null },
    clock: () -> Long = System::currentTimeMillis,
    sourceRoutes: () -> Map<String, OutboundNetworkRoute> = {
        installations.installations().associate { it.sourceId to OutboundNetworkRoute.DIRECT }
    },
) : AutoCloseable {
    val packagesRoot: Path = directory.resolve("packages")
    val runtimeDirectory: Path = directory.resolve("runtime")
    private val distribution = HttpSourceRepositoryDistribution()
    val packages =
        FileSourcePackageStore(
            packagesRoot,
            PackageArchiveStaging(directory.resolve("staging"), distribution, MemoryRepositoryHeaderStore(distribution::validateHeaders)),
        )
    private val overflow =
        ImageOverflowStore(directory.resolve("overflow")) {
            ImageBufferSettings.DEFAULT_OVERFLOW_QUOTA_BYTES
        }.also { it.prepare() }
    private val downloadStaging = ImageOverflowStore(directory.resolve("download-staging")) { Long.MAX_VALUE }.also { it.prepare() }
    val buffers = ImageOperationBuffers(overflow, { ImageBufferSettings() })
    val operations = RunnerOperations(buffers, downloadStaging, clock)
    val supervisor =
        RunnerSupervisor(
            launch,
            launcher,
            runtimeDirectory,
            packagesRoot,
            operations,
            scheduledNeeds,
            settings = settings,
            clock = clock,
            sourceRoutes = sourceRoutes,
            userAgent = { USER_AGENT },
        )
    val packageRuntime =
        RuntimeSourcePackageAdapter(
            packages,
            installations,
            RunnerPackageVerifier(launch, SystemRunnerProcessLauncher(), packagesRoot, runtimeDirectory),
            supervisor,
        )
    val client = RunnerClient(supervisor, operations, packageRuntime::revision, { preferences?.preferences(it).orEmpty() })
    val runtime = RuntimeSourceAdapter(client, packageRuntime::installedSources, supervisor::compatibility)

    /** Stores `test.kotlin` and records it as a ready installation of revision [revision]. */
    fun install(
        control: Path? = null,
        stats: Path? = null,
        identityMode: String = "offline",
        revision: String = "injected",
    ): AvailableSource {
        val source = store(packagesRoot, control, stats, identityMode)
        installations.createInstallation(SourceInstallation("test.kotlin", revision, SourceOriginKind.LOCAL_BUNDLED, null, null, source, 1))
        return source
    }

    override fun close() {
        supervisor.close()
    }

    companion object {
        /** The User-Agent the backend shares with the runner in these tests. */
        const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"

        val projectRoot: Path = Path.of(System.getProperty("manga.project.root"))

        val launch: RunnerLaunch by lazy {
            val main = projectRoot.resolve("packages/extractor-runner/dist/composition/main.js")
            check(Files.isRegularFile(main)) { "Build the runner first (prepareRunnerFixture)" }
            RunnerLaunch(listOf(node(), main.toString()), development = true)
        }

        fun manifest(identityMode: String = "offline"): String =
            """{"manifestVersion":1,"entrypoint":"index.mjs","id":"test.kotlin","name":"Kotlin consumer fixture",""" +
                """"language":"pt-BR","version":"1.0.0","capabilities":{"popular":false,"latestUpdates":false,"filters":true,""" +
                """"dynamicFilters":false,"preferences":true,"browserVerification":false,"imageUrlResolution":false,""" +
                """"upstreamIdentity":"$identityMode"}}"""

        /** Writes `test.kotlin` into `<packagesRoot>/<hash>/` as the package store does and returns its offer. */
        fun store(
            packagesRoot: Path,
            control: Path? = null,
            stats: Path? = null,
            identityMode: String = "offline",
            module: String = Files.readString(projectRoot.resolve("packages/extractor-runner/test/kotlin-source.mjs")),
            sourceId: String = "test.kotlin",
        ): AvailableSource {
            val manifest = manifest(identityMode).replace("\"test.kotlin\"", "\"$sourceId\"")
            val fixture =
                """{"manifest":$manifest,"control":${json(control)},"stats":${json(stats)},""" +
                    """"image":${json(projectRoot.resolve("packages/extractor-runner/test/fixtures/tall.png"))}}"""
            val files = linkedMapOf("index.mjs" to module, "fixture.json" to fixture, "sources.json" to """{"sources":[$manifest]}""")
            val digest = MessageDigest.getInstance("SHA-256")
            files.forEach { (name, text) -> digest.update((name + "\u0000" + text).toByteArray()) }
            val hash = HexFormat.of().formatHex(digest.digest())
            val target = Files.createDirectories(packagesRoot.resolve(hash).resolve("files"))
            files.forEach { (name, text) -> Files.writeString(target.resolve(name), text) }
            val inventory =
                files.entries.joinToString(",") { (name, text) ->
                    val bytes = text.toByteArray()
                    """{"path":"$name","bytes":${bytes.size},"sha256":"${HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(bytes),
                    )}"}"""
                }
            Files.writeString(
                target.parent.resolve("inventory.json"),
                """{"manifest":$manifest,"sources":[$manifest],"archiveBytes":1,"packageVersion":1,"files":[$inventory]}""",
            )
            return AvailableSource(
                SourceDescriptor(
                    sourceId,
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

        private fun json(path: Path?): String = path?.let { "\"" + it.toAbsolutePath().toString().replace("\\", "\\\\") + "\"" } ?: "null"

        private fun node(): String {
            val names = if (File.separatorChar == '\\') listOf("node.exe") else listOf("node")
            return System
                .getenv("PATH")
                .orEmpty()
                .split(File.pathSeparatorChar)
                .filter(String::isNotBlank)
                .flatMap { entry -> names.map { Path.of(entry).resolve(it) } }
                .firstOrNull(Files::isRegularFile)
                ?.toString() ?: "node"
        }
    }
}
