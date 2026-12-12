package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure

/** Every catalog or migration search needs text; blank queries never reach the cache or runner. */
internal object SearchQueries {
    private val requestIdPattern = Regex("[A-Za-z0-9_.:-]{1,128}")

    fun requireQuery(query: String) {
        if (query.isBlank()) throw SourceFailure("QUERY_REQUIRED")
        if (query.length > 4096) throw SourceFailure("INVALID_ARGUMENT")
    }

    fun requireRequestId(requestId: String) {
        if (!requestIdPattern.matches(requestId)) throw SourceFailure("INVALID_ARGUMENT")
    }
}
