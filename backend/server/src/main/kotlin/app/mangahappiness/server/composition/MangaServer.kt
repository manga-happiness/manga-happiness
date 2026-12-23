package app.mangahappiness.server.composition

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.server.scheduling.BackgroundWork
import io.ktor.server.application.Application
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.time.Clock

/**
 * The running backend and its startup and shutdown order. Startup fails before the server listens
 * when the database cannot be migrated or validated. [close] stops the background work first, then
 * the server, then the components, closing the connection pool last.
 */
class MangaServer private constructor(
    val components: ApplicationComponents,
    private val server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>,
    private val background: BackgroundWork,
    /** The port the server listens on (resolved when the configured port is 0). */
    val port: Int,
) : AutoCloseable {
    /** The Ktor application, whose routing tree the route coverage test walks. */
    val application: Application get() = server.application

    override fun close() {
        background.close()
        server.stop(GRACE_MILLIS, STOP_MILLIS)
        components.close()
    }

    companion object {
        private val logger = LoggerFactory.getLogger(MangaServer::class.java)
        private const val GRACE_MILLIS = 1_000L
        private const val STOP_MILLIS = 10_000L

        fun start(settings: ServerSettings): MangaServer = start(settings, null)

        /**
         * Starts with the image engine [images] builds and the [clock] of business records and chapter
         * check planning; only tests replace libvips or the system clock.
         */
        internal fun start(
            settings: ServerSettings,
            images: ((downloadDirectory: Path) -> ImageEngineSetup)?,
            clock: Clock = Clock.systemDefaultZone(),
        ): MangaServer {
            val components = ApplicationComponents(settings, images, clock)
            try {
                // Sources are the application's core: it does not come up without a working runner.
                if (settings.boolean("manga.runner-startup-check", true)) {
                    try {
                        components.sources.supervisor.verifyStartup()
                    } catch (failure: SourceFailure) {
                        throw IllegalStateException(
                            "The runner could not start (${failure.code}); see docs/configuration.md",
                        )
                    }
                }
                // libvips is the only image transformer: without it, or without a format, the backend does not come up.
                components.images.verify()
                // An output rewrite interrupted in its swap is completed or undone first, so the reconciliation,
                // the output removals and every request see each chapter whole.
                recoverRewrites(components)
                // A folder rename interrupted between the disk and the database is finished before anything reads it.
                components.downloads.folders.recover()
                // Every chapter with copies gets a downloaded chapter before any request is served, and before the
                // output removals; which copy stays is decided later, by reading their files in the background.
                components.downloads.reconciliation.register()
                components.downloads.outputRemovals.run()
                val server =
                    embeddedServer(
                        CIO,
                        port = settings.int("manga.port", 8080),
                        host = settings.string("manga.bind", "127.0.0.1"),
                    ) { module(components) }
                server.start(wait = false)
                val port =
                    runBlocking {
                        server.engine
                            .resolvedConnectors()
                            .first()
                            .port
                    }
                // The banner is the record right after "listening": the background work starts only after it.
                logger.info("Manga Happiness listening on port {}", port)
                logger.info("\n{}", StartupBanner.text())
                val background = BackgroundWork.start(components)
                components.restore.stopWork = { background.stopForRestore() }
                return MangaServer(components, server, background, port)
            } catch (failure: Throwable) {
                components.close()
                throw failure
            }
        }

        /**
         * Settles the `.processing/rewrite-*` work folders a stop left (swaps and container conversions):
         * one INFO line with the counts, one WARN line per kept chapter; ids and codes only, never paths.
         */
        private fun recoverRewrites(components: ApplicationComponents) {
            val recovery = components.downloads.outputRewriter.recover()
            if (recovery.completed + recovery.undone + recovery.discarded > 0) {
                logger.info(
                    "Interrupted output rewrites settled: completed={} undone={} discarded={}",
                    recovery.completed,
                    recovery.undone,
                    recovery.discarded,
                )
            }
            for ((download, code) in recovery.kept) {
                logger.warn("Interrupted rewrite of download {} kept for inspection: {}", download, code)
            }
        }
    }
}
