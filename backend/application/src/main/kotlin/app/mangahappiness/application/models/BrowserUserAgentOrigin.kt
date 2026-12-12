package app.mangahappiness.application.models

/** Where the shared User-Agent came from. */
enum class BrowserUserAgentOrigin {
    /** FlareSolverr's own browser: it ignores any other User-Agent and its cookies only work with it. */
    FLARESOLVERR,

    /** The challenge browser's Chromium, when FlareSolverr is not configured or not reachable. */
    BROWSER,

    /** The Chromium the image declares, until a solver answers. */
    IMAGE,
}
