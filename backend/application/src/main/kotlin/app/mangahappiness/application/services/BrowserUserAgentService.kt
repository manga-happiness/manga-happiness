package app.mangahappiness.application.services

import app.mangahappiness.application.models.BrowserUserAgent
import app.mangahappiness.application.models.BrowserUserAgentOrigin
import app.mangahappiness.application.ports.BrowserUserAgentProbe
import app.mangahappiness.application.stores.BrowserUserAgentStore
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The User-Agent every source session without one of its own shares with FlareSolverr and the challenge browser.
 * FlareSolverr ignores any User-Agent it is given and its cookies only work with its own, so the runner and the
 * challenge browser take FlareSolverr's; without FlareSolverr, the challenge browser's Chromium. A solver process
 * reports it ([refresh]), and a FlareSolverr solution with another one ([observe]) means FlareSolverr changed. The
 * last one observed is kept, so a restart keeps the sessions' identity and cookies; until there is one, [fallback]
 * (the Chromium the image declares) stands in.
 */
class BrowserUserAgentService(
    private val store: BrowserUserAgentStore,
    private val probe: BrowserUserAgentProbe,
    private val fallback: () -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    /** The shared User-Agent now, or null when no solver answered yet and the image declares no Chromium. */
    fun current(): BrowserUserAgent? =
        store.browserUserAgent() ?: fallback()?.let { BrowserUserAgent(it, BrowserUserAgentOrigin.IMAGE, observedAt = 0) }

    fun userAgent(): String? = current()?.userAgent

    /** [listener] receives every new shared User-Agent, after it is saved. */
    fun onChange(listener: (String) -> Unit) {
        listeners += listener
    }

    /** Asks a solver process now; a failure keeps the current User-Agent. Blocks while the solver answers. */
    fun refresh(): Boolean =
        try {
            observe(probe.probe())
            true
        } catch (_: RuntimeException) {
            false
        }

    /** A User-Agent a solver process reported: from [refresh], or the one a FlareSolverr solution came with. */
    @Synchronized
    fun observe(value: BrowserUserAgent) {
        require(value.origin != BrowserUserAgentOrigin.IMAGE) { "Only a solver reports the shared User-Agent" }
        val previous = store.browserUserAgent()
        if (previous != null && previous.userAgent == value.userAgent && previous.origin == value.origin) return
        val changed = (previous ?: current())?.userAgent != value.userAgent
        store.saveBrowserUserAgent(value.copy(observedAt = now()))
        if (changed) listeners.forEach { listener -> runCatching { listener(value.userAgent) } }
    }
}
