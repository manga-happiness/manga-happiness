package app.mangahappiness.application.models

/** The User-Agent source sessions share with FlareSolverr and the challenge browser. */
data class BrowserUserAgent(
    val userAgent: String,
    val origin: BrowserUserAgentOrigin,
    val observedAt: Long,
)
