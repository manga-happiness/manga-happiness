package app.mangahappiness.infrastructure.runtime.releases

import app.mangahappiness.application.RunnerAdministration
import app.mangahappiness.application.RunnerReleaseFailure
import app.mangahappiness.application.models.RunnerProcessStatus
import app.mangahappiness.application.services.RunnerAdministrationService
import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.runner.InstalledManifestVersion
import app.mangahappiness.domain.models.runner.RunnerIneligibility
import app.mangahappiness.domain.models.runner.RunnerReleaseState
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerUpdatePolicy
import app.mangahappiness.infrastructure.runtime.process.RunnerEnvironment
import app.mangahappiness.infrastructure.runtime.process.RunnerLaunch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

@Timeout(60)
class RunnerReleaseManagerTest {
    @TempDir lateinit var directory: Path

    private val origin = ReleaseOrigin()
    private val store = MemoryRunnerReleaseStore()
    private val clock = AtomicLong(1_000_000)
    private var installed = listOf(InstalledManifestVersion("pt.toonlivre", "ToonLivre", 1))
    private lateinit var manager: RunnerReleaseManager

    private val releases: Path get() = directory.resolve("business/runner/releases")

    @BeforeEach
    fun setUp() {
        manager = manager()
    }

    @AfterEach
    fun close() {
        manager.close()
        origin.close()
    }

    private fun manager(
        assetHosts: Set<String> = emptySet(),
        key: String? = origin.publicKeyPem(),
        chromium: String = "143.0.7499.4",
        impit: String? = "0.14.10",
        repository: String = ReleaseOrigin.REPOSITORY,
        contractLevels: List<String> = listOf("1.0"),
    ): RunnerReleaseManager {
        val image = Files.createDirectories(directory.resolve("image"))
        val keyFile = image.resolve("public-key.pem")
        Files.deleteIfExists(keyFile)
        key?.let { Files.writeString(keyFile, it) }
        val impitEngine = impit?.let { ""","impit":"$it"""" } ?: ""
        Files.writeString(
            image.resolve("runner-engines.json"),
            """{"node":"26.13.0","chromium":"$chromium","playwright":"1.58.0"$impitEngine}""",
        )
        Files.writeString(image.resolve("runner-release.json"), """{"version":"1.1.0"}""")
        val configuration =
            RunnerReleaseConfiguration(
                repository = repository,
                directory = releases,
                apiBase = java.net.URI(origin.base),
                originHosts = setOf(origin.authority),
                assetHosts = assetHosts,
                publicKey = keyFile,
                engines = image.resolve("runner-engines.json"),
                bundledManifest = image.resolve("runner-release.json"),
                allowHttp = true,
            )
        return RunnerReleaseManager(
            configuration,
            store,
            RunnerLaunch.PRODUCTION,
            installed = { installed },
            http = RunnerReleaseHttp(configuration, clock::get),
            contractLevels = contractLevels,
            clock = clock::get,
        )
    }

    private fun partials(): List<Path> =
        if (Files.isDirectory(releases)) {
            Files.list(releases).use {
                it
                    .filter { p ->
                        p.fileName.toString().startsWith(".")
                    }.toList()
            }
        } else {
            emptyList()
        }

    @Test
    fun `an eligible release is verified, stored by hash and started by the next runner start`() {
        val published = origin.publish("1.2.0")
        val overview = manager.check()
        assertEquals("1.1.0", overview.bundledVersion)
        assertEquals("1.2.0", overview.update?.version)
        assertTrue(origin.requests.none { it.endsWith(".tar.gz") }, "a check never downloads archives")

        manager.install("1.2.0")
        val sha = ReleaseOrigin.sha256(published.archive)
        assertTrue(Files.isRegularFile(releases.resolve(sha).resolve("runner/dist/composition/main.js")))
        assertTrue(Files.isRegularFile(releases.resolve(sha).resolve("runner-release.json")))
        assertEquals(RunnerReleaseState.ACTIVE, store.releases().single().state)
        assertTrue(partials().isEmpty())

        val start = manager.next()
        assertEquals(sha, start.release)
        assertEquals(
            releases
                .resolve(sha)
                .resolve("runner/dist/composition/main.js")
                .toAbsolutePath()
                .normalize()
                .toString(),
            start.launch.command.last(),
        )
        assertEquals(RunnerLaunch.PRODUCTION.command.dropLast(1), start.launch.command.dropLast(1), "the same launcher and Node")
        assertEquals("file:///opt/manga/node_modules/playwright/index.mjs", start.environment[RunnerEnvironment.PLAYWRIGHT_ENTRY])
        assertEquals("file:///opt/manga/node_modules/impit/index.wrapper.js", start.environment[RunnerEnvironment.IMPIT_ENTRY])

        manager.returnToBundled()
        assertNull(manager.next().release)
        assertTrue(Files.isDirectory(releases.resolve(sha)), "downloaded releases stay available")
        val previous = manager.overview()
        assertTrue(previous.previous)
        assertEquals("1.2.0", previous.previousVersion)
        manager.returnToPrevious()
        assertEquals(sha, manager.next().release)
    }

    @Test
    fun `the canonical signed bytes match the release tooling`() {
        val document =
            Json.parseToJsonElement(
                """{"version":"1.2.0","signature":"x","engines":{"node":">=26","chromium":">=140"},"bytes":12,"archive":"a","contract":["0.8"]}""",
            ) as JsonObject
        assertEquals(
            """{"archive":"a","bytes":12,"contract":["0.8"],"engines":{"chromium":">=140","node":">=26"},"version":"1.2.0"}""",
            RunnerReleaseManifests.signedBytes(document).decodeToString(),
        )
    }

    @Test
    fun `a release whose signature does not match is refused and leaves nothing behind`() {
        origin.publish("1.2.0", signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair())
        val overview = manager.check()
        assertEquals(
            RunnerIneligibility.INVALID_SIGNATURE,
            overview.offers
                .single()
                .ineligibility
                ?.code,
        )
        assertNull(overview.update)

        val failure = assertThrows(RunnerReleaseFailure::class.java) { manager.install("1.2.0") }
        assertEquals(RunnerReleaseFailure.INVALID_SIGNATURE, failure.code)
        assertTrue(store.releases().isEmpty())
        assertNull(manager.next().release, "the active version does not change")
        assertTrue(partials().isEmpty())
    }

    @Test
    fun `an archive that does not match its signed hash is deleted and the active version stays`() {
        origin.publish("1.2.0", declaredSha256 = "0".repeat(64))
        manager.check()
        val failure = assertThrows(RunnerReleaseFailure::class.java) { manager.install("1.2.0") }
        assertEquals(RunnerReleaseFailure.INVALID_HASH, failure.code)
        assertTrue(store.releases().isEmpty())
        assertTrue(partials().isEmpty())
        assertNull(manager.next().release)
    }

    @Test
    fun `an archive with a link entry is refused`() {
        origin.publish("1.2.0", archive = ReleaseOrigin.archive(mapOf("runner/dist/composition/main.js" to ByteArray(0)), type = '2'))
        manager.check()
        assertEquals(
            RunnerReleaseFailure.INVALID_ARCHIVE,
            assertThrows(RunnerReleaseFailure::class.java) { manager.install("1.2.0") }.code,
        )
        assertTrue(partials().isEmpty())
    }

    @Test
    fun `a download redirected to another host is refused and one to the asset host is followed`() {
        val published = origin.publish("1.2.0")
        val assets = ReleaseOrigin()
        val path = origin.assetPath(published, published.archiveName)
        val elsewhere = "${assets.base}/assets/${published.archiveName}"
        origin.routes[path] = { ReleaseOrigin.respond(it, 302, ByteArray(0), mapOf("Location" to elsewhere)) }
        assets.routes["/assets/${published.archiveName}"] = { ReleaseOrigin.respond(it, 200, published.archive) }
        manager.check()

        val refused = assertThrows(RunnerReleaseFailure::class.java) { manager.install("1.2.0") }
        assertEquals(RunnerReleaseFailure.REDIRECT_REFUSED, refused.code)
        assertTrue(assets.requests.isEmpty(), "the other host is never contacted")
        assertTrue(store.releases().isEmpty())
        assertTrue(partials().isEmpty())

        manager.close()
        manager = manager(assetHosts = setOf(assets.authority))
        manager.check()
        manager.install("1.2.0")
        assertEquals(RunnerReleaseState.ACTIVE, store.releases().single().state)
        assertEquals(1, assets.requests.size)
        assets.close()
    }

    @Test
    fun `a release needing a newer Chromium is not eligible and the highest eligible one is kept`() {
        origin.publish("1.3.0")
        origin.publish("1.4.0", chromium = ">=150")
        val overview = manager.check()
        val newest = overview.offers.first()
        assertEquals("1.4.0", newest.version)
        assertEquals(RunnerIneligibility.CHROMIUM, newest.ineligibility?.code)
        assertEquals(">=150", newest.ineligibility?.required)
        assertEquals("1.3.0", overview.update?.version)
        assertEquals(
            RunnerReleaseFailure.NOT_ELIGIBLE,
            assertThrows(RunnerReleaseFailure::class.java) { manager.install("1.4.0") }.code,
        )
    }

    @Test
    fun `a release is eligible only when the image's impit is inside its declared range`() {
        origin.publish("1.2.0", impit = ">=0.14.10 <0.15.0")
        origin.publish("1.3.0", impit = ">=0.15.0 <0.16.0")
        origin.publish("1.4.0", impit = ">=0.14.11 <0.15.0")
        val overview = manager.check()
        val needs = overview.offers.associate { it.version to it.ineligibility }
        assertNull(needs.getValue("1.2.0"))
        assertEquals(RunnerIneligibility.IMPIT, needs.getValue("1.3.0")?.code)
        assertEquals(">=0.15.0 <0.16.0", needs.getValue("1.3.0")?.required)
        assertEquals(RunnerIneligibility.IMPIT, needs.getValue("1.4.0")?.code)
        assertEquals("1.2.0", overview.update?.version)
    }

    @Test
    fun `a release without an impit range stays eligible, and one with it needs an image that has impit`() {
        manager.close()
        manager = manager(impit = null)
        origin.publish("1.2.0")
        origin.publish("1.3.0", impit = ">=0.14.10 <0.15.0")
        val overview = manager.check()
        val needs = overview.offers.associate { it.version to it.ineligibility }
        assertNull(needs.getValue("1.2.0"), "a release older than the impit client declares no range")
        assertEquals(RunnerIneligibility.IMPIT, needs.getValue("1.3.0")?.code)
        assertEquals("1.2.0", overview.update?.version)
    }

    @Test
    fun `a release with an unreadable impit range is ignored as an invalid manifest`() {
        origin.publish("1.2.0", impit = "latest")
        assertTrue(manager.check().offers.none { it.version == "1.2.0" })
    }

    @Test
    fun `a release dropping a manifest version in use names the blocking source`() {
        installed = installed + InstalledManifestVersion("pt.mangaflix", "MangaFlix", 2)
        origin.publish("1.2.0", manifestVersions = listOf(1))
        val offer = manager.check().offers.single()
        assertEquals(RunnerIneligibility.MANIFEST_VERSION, offer.ineligibility?.code)
        assertEquals("pt.mangaflix", offer.ineligibility?.sourceId)
        assertEquals("MangaFlix", offer.ineligibility?.sourceName)
    }

    @Test
    fun `a release outside the backend range or without a shared contract level is not used`() {
        origin.publish("2.0.0")
        origin.publish("1.5.0", contract = listOf("0.8", "0.9"))
        val offers = manager.check().offers
        assertEquals(listOf("1.5.0"), offers.map { it.version }, "2.0.0 is outside the range and is not offered")
        assertEquals(RunnerIneligibility.CONTRACT, offers.single().ineligibility?.code)
    }

    @Test
    fun `an active release on a retired contract selects the bundled runner immediately`() {
        origin.publish("1.2.0", contract = listOf("0.9"))
        manager(contractLevels = listOf("0.9")).use { previous ->
            previous.check()
            previous.install("1.2.0")
            checkNotNull(previous.next().release)
        }
        assertNull(manager.next().release)
        assertEquals(RunnerReleaseState.REJECTED, store.releases().single().state)
    }

    @Test
    fun `three failures before the handshake roll the release back, reject it and never offer it automatically`() {
        origin.publish("1.2.0")
        manager.check()
        manager.install("1.2.0")
        val start = manager.next()
        repeat(2) { manager.failed(start, null) }
        assertEquals(start.release, manager.next().release, "two failures are tolerated")

        manager.failed(start, null)
        assertNull(manager.next().release, "back to the bundled runner")
        val record = store.releases().single()
        assertEquals(RunnerReleaseState.REJECTED, record.state)
        assertEquals(RunnerReleaseManager.HANDSHAKE_FAILED, record.rejectionReason)
        val overview = manager.overview()
        assertEquals("1.2.0", overview.rejected.single().version)
        assertEquals(
            RunnerIneligibility.REJECTED,
            overview.offers
                .single()
                .ineligibility
                ?.code,
        )
        assertFalse(manager.installAutomatically())
        assertNull(manager.next().release)
    }

    @Test
    fun `repeated crashes soon after start roll back to the previous release that worked`() {
        origin.publish("1.2.0")
        manager.check()
        manager.install("1.2.0")
        val working = manager.next()
        manager.started(working)
        origin.publish("1.3.0")
        manager.check()
        manager.install("1.3.0")
        val failing = manager.next()
        repeat(3) {
            manager.started(failing)
            manager.failed(failing, 5_000)
        }
        assertEquals(working.release, manager.next().release)
        assertEquals(RunnerReleaseState.REJECTED, store.releases().single { it.version == "1.3.0" }.state)
    }

    @Test
    fun `automatic installs only a release newer than every stored one`() {
        origin.publish("1.2.0")
        manager.check()
        assertTrue(manager.installAutomatically())
        manager.returnToBundled()
        manager.check()
        assertFalse(manager.installAutomatically(), "a manual return stays until a newer release appears")
        origin.publish("1.3.0")
        manager.check()
        assertTrue(manager.installAutomatically())
        assertEquals("1.3.0", manager.overview().activeVersion)
    }

    @Test
    fun `the origin rate limit stops requests until its reset`() {
        val reset = clock.get() / 1000 + 600
        origin.routes["/repos/${ReleaseOrigin.REPOSITORY}/releases"] = {
            ReleaseOrigin.respond(it, 403, ByteArray(0), mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to reset.toString()))
        }
        val limited = assertThrows(RunnerReleaseFailure::class.java) { manager.check() }
        assertEquals(RunnerReleaseFailure.RATE_LIMITED, limited.code)
        assertEquals(reset * 1000, limited.retryAt)
        val count = origin.requests.size
        assertEquals(RunnerReleaseFailure.RATE_LIMITED, assertThrows(RunnerReleaseFailure::class.java) { manager.check() }.code)
        assertEquals(count, origin.requests.size, "nothing is sent before the reset")
        assertEquals(RunnerReleaseFailure.RATE_LIMITED, manager.overview().lastCheckError)
    }

    @Test
    fun `updates are unavailable without a public key, an origin or with a development command`() {
        manager.close()
        manager = manager(key = null)
        assertEquals(RunnerReleaseFailure.KEY_MISSING, manager.overview().unavailable)
        assertEquals(RunnerReleaseFailure.KEY_MISSING, assertThrows(RunnerReleaseFailure::class.java) { manager.check() }.code)
        manager.close()
        manager = manager(repository = "")
        assertEquals(RunnerReleaseFailure.NOT_CONFIGURED, manager.overview().unavailable)
        val development =
            RunnerReleaseManager(
                RunnerReleaseConfiguration(ReleaseOrigin.REPOSITORY, releases),
                store,
                RunnerLaunch(listOf("node", "main.js"), development = true),
                installed = { installed },
            )
        assertEquals(RunnerReleaseFailure.DEVELOPMENT, development.overview().unavailable)
        assertTrue(development.next().launch.development)
        development.close()
        assertTrue(origin.requests.isEmpty())
    }

    @Test
    fun `the update policy drives the periodic check and policy off never contacts the origin`() {
        origin.publish("1.2.0")
        var settings = RunnerSettings(updatePolicy = RunnerUpdatePolicy.OFF)
        val settingsStore =
            object : RunnerSettingsStore {
                override fun runnerSettings() = settings

                override fun saveRunnerSettings(settings: RunnerSettings) = Unit
            }
        val idle =
            object : RunnerAdministration {
                override fun status() = RunnerProcessStatus("STOPPED", null, null, false, null, 0, null, null)

                override fun activeOperations() = 0

                override fun restart() = 0
            }
        val service = RunnerAdministrationService(settingsStore, manager, idle, { 4 }, clock::get, Random(1))
        repeat(3) {
            service.tick()
            clock.addAndGet(RunnerAdministrationService.CHECK_INTERVAL * 2)
        }
        assertTrue(origin.requests.isEmpty(), "policy off never contacts the origin")

        settings = settings.copy(updatePolicy = RunnerUpdatePolicy.NOTIFY)
        service.tick()
        clock.addAndGet(RunnerAdministrationService.CHECK_INTERVAL)
        service.tick()
        assertEquals("1.2.0", manager.overview().update?.version)
        assertTrue(origin.requests.none { it.endsWith(".tar.gz") }, "notify never downloads before the choice")
        assertTrue(store.releases().isEmpty())

        settings = settings.copy(updatePolicy = RunnerUpdatePolicy.AUTOMATIC)
        clock.addAndGet(RunnerAdministrationService.CHECK_INTERVAL * 2)
        service.tick()
        clock.addAndGet(RunnerAdministrationService.CHECK_INTERVAL * 2)
        service.tick()
        assertEquals("1.2.0", manager.overview().activeVersion)
    }
}
