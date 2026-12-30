package app.mangahappiness.domain.models.runner

/** What the administrator uses a challenge solver for. */
enum class SolverScope {
    /** The challenge page Cloudflare shows in place of a site. */
    CHALLENGES,

    /** Pages of a source whose site refuses the server; they come from a solver that opened the site, so it needs [CHALLENGES]. */
    PAGES,

    /** A check the site itself asks for one action, passed in an automatic browser a source drives. */
    SITE_CHECKS,
}
