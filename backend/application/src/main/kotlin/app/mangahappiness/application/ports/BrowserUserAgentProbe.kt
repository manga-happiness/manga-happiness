package app.mangahappiness.application.ports

import app.mangahappiness.application.models.BrowserUserAgent

/**
 * Asks a solver process for the User-Agent to share: FlareSolverr's own, or its Chromium's when FlareSolverr is not
 * configured or not reachable. Blocks until it answers; fails with an exception otherwise.
 */
fun interface BrowserUserAgentProbe {
    fun probe(): BrowserUserAgent
}
