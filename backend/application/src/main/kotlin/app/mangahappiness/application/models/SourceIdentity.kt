package app.mangahappiness.application.models

/** An administrator's access identity for one source session. */
data class SourceIdentity(
    /**
     * A User-Agent of the source's own, which its requests and challenge browser use and which skips FlareSolverr
     * (whose cookies only work with its own User-Agent); null to share FlareSolverr's again.
     */
    val userAgent: String?,
    val cookies: List<InitialCookie> = emptyList(),
) {
    override fun toString(): String = "SourceIdentity(redacted)"
}
