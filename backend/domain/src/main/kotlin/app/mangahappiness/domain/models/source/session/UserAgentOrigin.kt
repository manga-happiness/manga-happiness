package app.mangahappiness.domain.models.source.session

/**
 * Where the User-Agent of a source session comes from: [SHARED] with the challenge browser, the source's [OWN], set by
 * an administrator, or that of the [SOLVER] whose solution the session uses.
 */
enum class UserAgentOrigin { SHARED, OWN, SOLVER }
