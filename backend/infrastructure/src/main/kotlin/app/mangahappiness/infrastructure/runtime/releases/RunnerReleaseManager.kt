package app.mangahappiness.infrastructure.runtime.releases

import app.mangahappiness.application.RunnerReleaseFailure
import app.mangahappiness.application.RunnerReleases
import app.mangahappiness.application.models.RunnerReleaseOffer
import app.mangahappiness.application.models.RunnerReleaseOverview
import app.mangahappiness.application.models.RunnerReleaseRecord
import app.mangahappiness.application.stores.RunnerReleaseStore
import app.mangahappiness.domain.models.runner.InstalledManifestVersion
import app.mangahappiness.domain.models.runner.RunnerIneligibility
import app.mangahappiness.domain.models.runner.RunnerReleaseState
import app.mangahappiness.domain.models.runner.RunnerVersion
import app.mangahappiness.domain.services.RunnerReleaseBusinessService
import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.process.RunnerEnvironment
import app.mangahappiness.infrastructure.runtime.process.RunnerLaunch
import app.mangahappiness.infrastructure.runtime.process.RunnerLaunchSource
import app.mangahappiness.infrastructure.runtime.process.RunnerStart
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.PublicKey
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Runner releases of this server and the command of each runner start.
 *
 * - [check] reads the release list and the signed manifests of the origin (never archives);
 *   manifests that fail their Ed25519 signature are kept only to show why they are refused.
 * - [install] downloads the archive of an eligible release, checks its size and SHA-256 against the
 *   signed manifest, extracts it safely into a partial folder and publishes it atomically as
 *   `<directory>/<sha256>/`; partial data is deleted on any failure and the active version stays.
 *   The release becomes active for the next start; the running generation is never interrupted.
 * - [next] answers the active release (through the image's launcher and Node, with the image's
 *   Playwright) or the bundled runner; a development command disables releases entirely.
 * - Three failures before the handshake, or three unexpected ends within [CRASH_WINDOW] of their
 *   start, of the active release roll it back: it is rejected (never offered again automatically)
 *   and the previous version that worked, or the bundled runner, becomes active.
 */
class RunnerReleaseManager(
    private val configuration: RunnerReleaseConfiguration,
    private val store: RunnerReleaseStore,
    private val bundled: RunnerLaunch,
    private val installed: () -> List<InstalledManifestVersion>,
    private val http: RunnerReleaseHttp = RunnerReleaseHttp(configuration),
    private val contractLevels: Collection<String> = ProcessContract.bundled.levels,
    private val rules: RunnerReleaseBusinessService = RunnerReleaseBusinessService(),
    private val clock: () -> Long = System::currentTimeMillis,
) : RunnerReleases,
    RunnerLaunchSource,
    AutoCloseable {
    private val work = ReentrantLock()
    private val failuresLock = Any()
    private val directory: Path = configuration.directory.toAbsolutePath().normalize()
    private val publicKey: PublicKey? = RunnerReleaseManifests.publicKey(configuration.publicKey)
    private val bundledVersion: String? = RunnerReleaseManifests.bundledVersion(configuration.bundledManifest)

    @Volatile private var lastCheck: Check? = null

    private var failing: String? = null
    private var startFailures = 0
    private val crashes = ArrayDeque<Long>()

    private class Check(
        val at: Long,
        val releases: List<Found>,
        val error: String?,
    )

    private class Found(
        val published: PublishedRunnerRelease,
        val parsed: RunnerReleaseManifests.Parsed,
        val signed: Boolean,
    )

    /** Deletes partial downloads and extractions a previous process left behind. */
    fun prepare() {
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return
        Files
            .list(directory)
            .use { entries ->
                entries.filter { it.fileName.toString().startsWith(PARTIAL_PREFIX) }.toList()
            }.forEach(::delete)
    }

    override fun next(): RunnerStart {
        if (bundled.development) return bundled.next()
        val active = store.releases().firstOrNull { it.state == RunnerReleaseState.ACTIVE } ?: return bundled.next()
        val folder = directory.resolve(active.sha256)
        if (!Files.isRegularFile(entry(folder), NOFOLLOW_LINKS)) {
            logger.warn("Runner release {} has no files; returning to the bundled runner", active.version)
            store.reject(active.sha256, MISSING_FILES, clock())
            return bundled.next()
        }
        val manifest = folder.resolve(RunnerReleaseHttp.MANIFEST_ASSET)
        val supported =
            runCatching {
                Files.newInputStream(manifest, NOFOLLOW_LINKS).use { input ->
                    val limit = RunnerReleaseHttp.MAX_MANIFEST_BYTES.toInt()
                    val bytes = input.readNBytes(limit + 1)
                    bytes.size <= limit &&
                        RunnerReleaseManifests
                            .parse(bytes)
                            .manifest.contract
                            .any { it in contractLevels }
                }
            }.getOrDefault(false)
        if (!supported) {
            store.reject(active.sha256, INCOMPATIBLE_CONTRACT, clock())
            return bundled.next()
        }
        return RunnerStart(
            RunnerLaunch.release(folder),
            mapOf(
                RunnerEnvironment.PLAYWRIGHT_ENTRY to configuration.playwrightEntry,
                RunnerEnvironment.IMPIT_ENTRY to configuration.impitEntry,
            ),
            active.sha256,
        )
    }

    override fun started(start: RunnerStart) {
        val release = start.release ?: return
        synchronized(failuresLock) {
            if (failing == release) {
                startFailures = 0
            }
        }
        store.markWorked(release, clock())
    }

    override fun failed(
        start: RunnerStart,
        lived: Long?,
    ) {
        val release = start.release ?: return
        val now = clock()
        val reason =
            synchronized(failuresLock) {
                if (failing != release) {
                    failing = release
                    startFailures = 0
                    crashes.clear()
                }
                if (lived == null) {
                    startFailures++
                } else if (lived < CRASH_WINDOW) {
                    crashes.addLast(now)
                }
                while (crashes.isNotEmpty() && now - crashes.first() > CRASH_PERIOD) crashes.removeFirst()
                when {
                    startFailures >= ROLLBACK_FAILURES -> HANDSHAKE_FAILED
                    crashes.size >= ROLLBACK_FAILURES -> CRASHED
                    else -> return
                }.also {
                    failing = null
                    startFailures = 0
                    crashes.clear()
                }
            }
        rollback(release, reason, now)
    }

    override fun overview(): RunnerReleaseOverview {
        val records = store.releases()
        val active = records.firstOrNull { it.state == RunnerReleaseState.ACTIVE }
        val previous = previous(records, active)
        val check = lastCheck
        val current = (active?.version ?: bundledVersion)?.let(RunnerVersion::parse)
        val engines = RunnerReleaseManifests.engines(configuration.engines)
        val sources = runCatching(installed).getOrDefault(emptyList())
        val offers =
            check
                ?.releases
                .orEmpty()
                .filter { rules.offered(it.parsed.manifest) }
                .distinctBy { it.parsed.manifest.version.text }
                .sortedByDescending { it.parsed.manifest.version }
                .map { found ->
                    val manifest = found.parsed.manifest
                    val record = records.firstOrNull { it.sha256 == manifest.sha256 }
                    val ineligibility =
                        when {
                            !found.signed -> RunnerIneligibility(RunnerIneligibility.INVALID_SIGNATURE)
                            record?.state == RunnerReleaseState.REJECTED -> RunnerIneligibility(RunnerIneligibility.REJECTED)
                            else -> rules.ineligibility(manifest, contractLevels, engines, sources)
                        }
                    RunnerReleaseOffer(
                        version = manifest.version.text,
                        ineligibility = ineligibility,
                        downloaded = record != null && record.state != RunnerReleaseState.REJECTED && stored(record.sha256),
                        active = active?.sha256 == manifest.sha256,
                        newer = current == null || manifest.version > current,
                    )
                }
        return RunnerReleaseOverview(
            unavailable = unavailable(),
            bundledVersion = bundledVersion,
            activeVersion = active?.version,
            previous = previous != null,
            previousVersion = previous?.getOrNull()?.version,
            lastCheckAt = check?.at,
            lastCheckError = check?.error,
            offers = offers,
            rejected = records.filter { it.state == RunnerReleaseState.REJECTED }.sortedByDescending { it.rejectedAt },
        )
    }

    override fun check(): RunnerReleaseOverview {
        requireAvailable()
        if (!work.tryLock()) throw RunnerReleaseFailure(RunnerReleaseFailure.BUSY)
        try {
            val key = checkNotNull(publicKey)
            val found =
                try {
                    http.releases().take(MAX_RELEASES).mapNotNull { published ->
                        val bytes = http.bytes(published.manifest, RunnerReleaseHttp.MAX_MANIFEST_BYTES)
                        val parsed =
                            try {
                                RunnerReleaseManifests.parse(bytes)
                            } catch (_: RunnerReleaseFailure) {
                                logger.info("Ignoring a runner release with an invalid manifest")
                                return@mapNotNull null
                            }
                        Found(published, parsed, RunnerReleaseManifests.verify(parsed.document, key))
                    }
                } catch (failure: RunnerReleaseFailure) {
                    lastCheck = Check(clock(), lastCheck?.releases.orEmpty(), failure.code)
                    throw failure
                }
            lastCheck = Check(clock(), found, null)
        } finally {
            work.unlock()
        }
        return overview()
    }

    override fun install(version: String): RunnerReleaseOverview {
        requireAvailable()
        if (!work.tryLock()) throw RunnerReleaseFailure(RunnerReleaseFailure.BUSY)
        try {
            installLocked(version)
        } finally {
            work.unlock()
        }
        return overview()
    }

    override fun installAutomatically(): Boolean {
        if (unavailable() != null) return false
        val overview = overview()
        val best = overview.offers.filter { it.eligible }.maxByOrNull { RunnerVersion.parse(it.version)!! } ?: return false
        val known =
            (store.releases().map { it.version } + listOfNotNull(bundledVersion))
                .mapNotNull(RunnerVersion::parse)
                .maxOrNull()
        val candidate = RunnerVersion.parse(best.version) ?: return false
        if (known != null && candidate <= known) return false
        logger.info("Installing runner release {} for the next start", best.version)
        install(best.version)
        return true
    }

    override fun returnToPrevious(): RunnerReleaseOverview {
        if (bundled.development) throw RunnerReleaseFailure(RunnerReleaseFailure.DEVELOPMENT)
        val records = store.releases()
        val previous =
            previous(records, records.firstOrNull { it.state == RunnerReleaseState.ACTIVE })
                ?: throw RunnerReleaseFailure(RunnerReleaseFailure.NO_PREVIOUS)
        store.activate(previous.getOrNull()?.sha256, clock())
        return overview()
    }

    override fun returnToBundled(): RunnerReleaseOverview {
        if (bundled.development) throw RunnerReleaseFailure(RunnerReleaseFailure.DEVELOPMENT)
        store.activate(null, clock())
        return overview()
    }

    override fun close() = http.close()

    private fun installLocked(version: String) {
        val found =
            lastCheck
                ?.releases
                .orEmpty()
                .firstOrNull { it.parsed.manifest.version.text == version && rules.offered(it.parsed.manifest) }
                ?: throw RunnerReleaseFailure(RunnerReleaseFailure.NOT_FOUND)
        if (!found.signed) throw RunnerReleaseFailure(RunnerReleaseFailure.INVALID_SIGNATURE)
        val manifest = found.parsed.manifest
        val records = store.releases()
        if (records.any { it.sha256 == manifest.sha256 && it.state == RunnerReleaseState.REJECTED }) {
            throw RunnerReleaseFailure(RunnerReleaseFailure.NOT_ELIGIBLE)
        }
        val engines = RunnerReleaseManifests.engines(configuration.engines)
        if (rules.ineligibility(manifest, contractLevels, engines, installed()) != null) {
            throw RunnerReleaseFailure(RunnerReleaseFailure.NOT_ELIGIBLE)
        }
        if (!stored(manifest.sha256)) {
            val archive = found.published.assets[manifest.archive] ?: throw RunnerReleaseFailure(RunnerReleaseFailure.NOT_FOUND)
            fetchAndStore(found, archive)
        }
        store.add(manifest.version.text, manifest.sha256, clock())
        store.activate(manifest.sha256, clock())
        logger.info("Runner release {} is active for the next start", manifest.version)
    }

    /** Downloads, verifies and publishes the archive of [found]; nothing partial survives a failure. */
    private fun fetchAndStore(
        found: Found,
        archive: java.net.URI,
    ) {
        val manifest = found.parsed.manifest
        Files.createDirectories(directory)
        check(Files.isDirectory(directory, NOFOLLOW_LINKS))
        val token = UUID.randomUUID().toString()
        val download = directory.resolve("$PARTIAL_PREFIX$token.tar.gz")
        val extraction = directory.resolve("$PARTIAL_PREFIX$token")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestOutputStream(Files.newOutputStream(download, CREATE_NEW, WRITE), digest).use { output ->
                http.download(archive, manifest.bytes, output)
            }
            if (HexFormat.of().formatHex(digest.digest()) != manifest.sha256) {
                logger.warn("Runner release {} does not match its signed hash", manifest.version)
                throw RunnerReleaseFailure(RunnerReleaseFailure.INVALID_HASH)
            }
            RunnerReleaseArchive.extract(download, extraction)
            if (!Files.isRegularFile(entry(extraction), NOFOLLOW_LINKS)) throw RunnerReleaseFailure(RunnerReleaseFailure.INVALID_ARCHIVE)
            Files.write(
                extraction.resolve(RunnerReleaseHttp.MANIFEST_ASSET),
                found.parsed.document
                    .toString()
                    .encodeToByteArray(),
                CREATE_NEW,
            )
            readable(extraction)
            val target = directory.resolve(manifest.sha256)
            if (Files.exists(target, NOFOLLOW_LINKS)) delete(target)
            Files.move(extraction, target, ATOMIC_MOVE)
        } catch (failure: IOException) {
            logger.warn("Runner release {} could not be stored: {}", manifest.version, failure.javaClass.simpleName)
            throw RunnerReleaseFailure(RunnerReleaseFailure.INVALID_ARCHIVE)
        } finally {
            delete(download)
            delete(extraction)
        }
    }

    private fun rollback(
        release: String,
        reason: String,
        now: Long,
    ) {
        val records = store.releases()
        val failed = records.firstOrNull { it.sha256 == release } ?: return
        val back =
            failed.previousSha256
                ?.let { sha -> records.firstOrNull { it.sha256 == sha } }
                ?.takeIf { it.state != RunnerReleaseState.REJECTED && it.workedAt != null && stored(it.sha256) }
        store.reject(release, reason, now)
        store.activate(back?.sha256, now)
        logger.warn(
            "Runner release {} failed to start ({}); rolled back to {}",
            failed.version,
            reason,
            back?.version ?: "the bundled runner",
        )
    }

    /**
     * The version a return to the previous one would use: the release active before the current one
     * (or the bundled runner), else, while the bundled runner is active, the last release activated.
     * Wrapped in a [Result] whose null value is the bundled runner; null when there is none.
     */
    private fun previous(
        records: List<RunnerReleaseRecord>,
        active: RunnerReleaseRecord?,
    ): Result<RunnerReleaseRecord?>? {
        if (active != null) {
            val before =
                active.previousSha256
                    ?.let { sha -> records.firstOrNull { it.sha256 == sha } }
                    ?.takeIf { it.state != RunnerReleaseState.REJECTED && stored(it.sha256) }
            return Result.success(before)
        }
        val last =
            records
                .filter { it.state == RunnerReleaseState.AVAILABLE && it.activatedAt != null && stored(it.sha256) }
                .maxByOrNull { it.activatedAt!! }
                ?: return null
        return Result.success(last)
    }

    private fun unavailable(): String? =
        when {
            bundled.development -> RunnerReleaseFailure.DEVELOPMENT
            !configuration.configured -> RunnerReleaseFailure.NOT_CONFIGURED
            publicKey == null -> RunnerReleaseFailure.KEY_MISSING
            else -> null
        }

    private fun requireAvailable() {
        unavailable()?.let { throw RunnerReleaseFailure(it) }
    }

    private fun stored(sha256: String): Boolean = Files.isRegularFile(entry(directory.resolve(sha256)), NOFOLLOW_LINKS)

    private fun entry(folder: Path): Path = folder.resolve("runner/dist/composition/main.js")

    /** Opens a published release to the package-store group, which the runner user reads through. */
    private fun readable(root: Path) {
        if ("posix" !in root.fileSystem.supportedFileAttributeViews()) return
        Files.walk(root).use { paths ->
            paths.forEach { path ->
                val permissions = if (Files.isDirectory(path, NOFOLLOW_LINKS)) "rwxr-x---" else "rw-r-----"
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions))
            }
        }
    }

    private fun delete(path: Path) {
        if (!Files.exists(path, NOFOLLOW_LINKS)) return
        runCatching {
            if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                Files.walk(path).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
            } else {
                Files.deleteIfExists(path)
            }
        }
    }

    companion object {
        /** Unexpected ends within this time of their start count toward a rollback. */
        const val CRASH_WINDOW = 120_000L
        private const val CRASH_PERIOD = 15L * 60 * 1000
        private const val ROLLBACK_FAILURES = 3
        private const val MAX_RELEASES = 20
        private const val PARTIAL_PREFIX = ".partial-"
        const val HANDSHAKE_FAILED = "HANDSHAKE_FAILED"
        const val CRASHED = "CRASHED"
        const val MISSING_FILES = "MISSING_FILES"
        const val INCOMPATIBLE_CONTRACT = "INCOMPATIBLE_CONTRACT"
        private val logger = LoggerFactory.getLogger(RunnerReleaseManager::class.java)
    }
}
