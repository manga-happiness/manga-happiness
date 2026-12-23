package app.mangahappiness.server.scheduling

import app.mangahappiness.server.composition.ApplicationComponents
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components

/**
 * The periodic work of the backend, each task in its own fixed-delay loop with its configurable
 * delay. Tasks whose failures are expected (an unavailable runner, tracker or webhook target) are
 * wrapped so a failure only waits for the next run.
 */
object QueueLifecycle {
    fun start(components: ApplicationComponents): FixedDelayLoops {
        val settings = components.settings
        val loops = FixedDelayLoops(components.blocking)
        val queueDelay = settings.long("manga.scheduler-delay-ms", 500)
        loops.every("queue", queueDelay) {
            components.downloads.coordinator.tick()
            components.downloads.processing.tick()
        }
        loops.every("source-reconciliation", queueDelay) { components.downloads.sourceLifecycle.reconcile() }
        // Settles chapters a list change joined, then deletes the outputs recorded for removal.
        loops.every("downloaded-chapters", queueDelay) {
            components.downloads.reconciliation.run()
            components.downloads.outputRemovals.run()
        }
        // Renames work folders, then moves the chapters outside the folder of their work, a bounded step at a time.
        loops.every("work-folders", queueDelay) { components.downloads.folders.tick() }
        // Delivers queued tracker sends; a failing provider only delays its own sends.
        loops.every("tracker-sync", settings.long("manga.tracker-sync-delay-ms", 2000)) {
            runCatching { components.trackers.sync.tick() }
        }
        // Starts the periodic library synchronizations of tracker connections that are due; each run has its own thread.
        loops.every("tracker-library-sync", settings.long("manga.tracker-library-sync-delay-ms", 60_000)) {
            runCatching { components.trackers.librarySync.tick() }
        }
        // Starts the scheduled chapter check when it is due; the run itself happens in its own threads.
        loops.every("chapter-checks", settings.long("manga.chapter-check-delay-ms", 60_000)) {
            runCatching { components.library.chapterChecks.tick() }
        }
        // Turns the works that waited for a verification nobody solved into update errors.
        loops.every("update-errors", queueDelay) { components.library.updateErrors.reconcile() }
        // Admits the chapters discovered outside a running check, such as by opening a stale work.
        loops.every("automatic-downloads", settings.long("manga.automatic-download-delay-ms", 5000)) {
            runCatching {
                components.library.automaticDownloads.tick(
                    components.library.chapterChecks
                        .running()
                        ?.id,
                )
            }
        }
        // Runs the removals left pending by readings that went idle.
        loops.every("automatic-removal", settings.long("manga.automatic-removal-delay-ms", 60_000)) {
            runCatching { components.library.automaticRemoval.tick() }
        }
        // Creates webhook deliveries for new domain events and sends the due ones.
        loops.every("webhooks", settings.long("manga.webhook-delay-ms", 1000)) {
            runCatching { components.webhooks.deliveries.tick() }
        }
        // Discards chapter import sessions left without activity past their expiry, with their files.
        loops.every("import-expiry", settings.long("manga.import-expiry-delay-ms", 600_000)) {
            runCatching { components.imports.service.expire() }
        }
        // Starts the scheduled refresh of every repository index when it is due; it runs in its own thread.
        loops.every("repository-refresh", settings.long("manga.repository-refresh-delay-ms", 60_000)) {
            runCatching { components.sources.repositoryRefreshes.tick() }
        }
        // Restores the persisted solver limit after the runner starts or restarts.
        loops.every("challenge-solver-sync", settings.long("manga.challenge-solver-sync-delay-ms", 5000)) {
            runCatching { components.sources.challengeSolver.synchronize() }
        }
        // Checks runner releases when the update policy's spaced check is due (never with the policy off).
        loops.every("runner-releases", settings.long("manga.runner-release-delay-ms", 60_000)) {
            runCatching { components.sources.runnerAdministration.tick() }
        }
        // Creates the scheduled backup when it is due; a backup in progress only delays this loop.
        loops.every("backups", settings.long("manga.backup-delay-ms", 60_000)) {
            runCatching { components.backups.service.tick() }
        }
        return loops
    }
}
