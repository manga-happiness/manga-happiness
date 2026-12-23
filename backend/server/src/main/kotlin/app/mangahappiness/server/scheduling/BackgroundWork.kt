package app.mangahappiness.server.scheduling

import app.mangahappiness.server.composition.ApplicationComponents

/**
 * The work the backend runs besides answering requests: the fixed-delay loops and the chapter
 * maintenance worker, each enabled by its setting. [close] stops them all and
 * waits for them; a maintenance run in progress stays running, to resume at the next start.
 * [stopForRestore] cancels the maintenance run first, so a restore never carries one over.
 */
class BackgroundWork private constructor(
    private val components: ApplicationComponents,
    private val loops: FixedDelayLoops?,
    private val maintenance: ChapterMaintenanceRunner?,
) : AutoCloseable {
    override fun close() {
        // A chapter being rewritten gives up, so the loops end without waiting for it.
        components.downloads.folders.stop()
        runCatching { loops?.close() }
        runCatching { maintenance?.close() }
    }

    /**
     * Stops everything before a restore is applied: the active maintenance run, of any kind, is
     * cancelled (its chapter in progress keeps its original output) and ends cancelled, then the work
     * stops.
     */
    fun stopForRestore() {
        val chapterMaintenance = components.chapterMaintenance
        chapterMaintenance.administration.cancel()
        // The import queue stops too: the chapter being promoted ends, and the next start goes on from it.
        runCatching { components.imports.service.close() }
        close()
        // Without a worker (or one that stopped first), the cancelling run is closed here.
        chapterMaintenance.service.settleCancelling()
    }

    companion object {
        fun start(components: ApplicationComponents): BackgroundWork {
            val settings = components.settings
            val loops = if (settings.boolean("manga.scheduler-enabled", true)) QueueLifecycle.start(components) else null
            // Not a loop: it puts the waiting chapters in the folder of their work once and ends.
            if (loops != null) components.downloads.folders.start()
            val maintenance =
                if (settings.boolean("manga.chapter-maintenance-enabled", true)) {
                    ChapterMaintenanceRunner(components.chapterMaintenance.service).also { it.start() }
                } else {
                    null
                }
            return BackgroundWork(components, loops, maintenance)
        }
    }
}
