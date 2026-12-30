package app.mangahappiness.domain.models.runner

/** What API a challenge solver speaks, and so the [scopes] it can have. */
enum class SolverService(
    val scopes: Set<SolverScope>,
) {
    /** The FlareSolverr protocol (`/v1`) and browser sessions of its own. */
    TRAWL(SolverScope.entries.toSet()),

    /** Only the FlareSolverr protocol (`/v1`). */
    FLARESOLVERR(setOf(SolverScope.CHALLENGES, SolverScope.PAGES)),
}
