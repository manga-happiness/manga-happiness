package app.mangahappiness.server.security

import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.server.http.routingSegments
import app.mangahappiness.server.http.session

/** Minimum access of an API route; [role] is null only for [PUBLIC]. */
enum class RouteAccess(
    val role: UserRole?,
) {
    PUBLIC(null),
    READER(UserRole.READER),
    CURATOR(UserRole.CURATOR),
    ADMIN(UserRole.ADMIN),
}

/**
 * How a protected route authenticates its caller. Session routes accept only the session cookie;
 * reading API consumption routes accept only the `X-API-Key` header, and OPDS routes only HTTP Basic
 * with the user `opds` and a key as the password, so a key never reaches management or administration
 * routes and a session never reads through the reading API or OPDS.
 */
enum class RouteAuthentication {
    SESSION,
    API_KEY,
    OPDS_BASIC,
}

/**
 * The single declaration of who may call each API route and WebSocket path, and how they
 * authenticate. Every route registered under `/api` must appear here (the route coverage test walks
 * the server's routing tree and fails otherwise). Paths are compared in the segments routing uses
 * ([routingSegments]), so every spelling of a path gets the rule of the route it reaches; an `/api`
 * request no rule declares answers `404` (or `405` when its path is declared for other methods)
 * before routing, so an undeclared route is never reached at all.
 */
object RoutePolicy {
    class Rule(
        val method: String,
        val pattern: String,
        val access: RouteAccess,
        val authentication: RouteAuthentication,
    ) {
        internal val segments: List<String> = pattern.removePrefix("/").split('/')

        /** Variable segments make a rule less specific; among equals, the longer pattern wins. */
        internal val variables: Int = segments.count { it.startsWith('{') }

        /** True when [path] has as many segments and every literal segment is equal, as routing compares them. */
        fun matches(path: String): Boolean = matches(routingSegments(path))

        /**
         * True when the decoded [parts] are as many as the segments of the pattern and every literal
         * segment is equal; a variable segment takes any non-empty value, an encoded `/` included.
         */
        fun matches(parts: List<String>): Boolean =
            parts.size == segments.size &&
                segments.indices.all { index ->
                    val segment = segments[index]
                    if (segment.startsWith('{')) parts[index].isNotEmpty() else segment == parts[index]
                }
    }

    private val table = mutableListOf<Rule>()

    private fun rule(
        access: RouteAccess,
        method: String,
        vararg patterns: String,
        authentication: RouteAuthentication = RouteAuthentication.SESSION,
    ) = patterns.forEach { table += Rule(method, it, access, authentication) }

    init {
        rule(RouteAccess.PUBLIC, "GET", "/api/health", "/api/setup")
        rule(RouteAccess.PUBLIC, "POST", "/api/setup", "/api/auth/login", "/api/auth/login/second-factor")
        // Every account sees and ends its own sessions and manages its own second factor.
        rule(RouteAccess.READER, "GET", "/api/me/sessions", "/api/me/second-factor")
        rule(RouteAccess.READER, "DELETE", "/api/me/sessions/{id}")
        rule(
            RouteAccess.READER,
            "POST",
            "/api/me/sessions/end-others",
            "/api/me/second-factor/setup",
            "/api/me/second-factor/confirm",
            "/api/me/second-factor/recovery-codes",
            "/api/me/second-factor/disable",
        )
        rule(RouteAccess.ADMIN, "DELETE", "/api/users/{id}/second-factor")
        // The reading API contract and its Swagger UI page hold no library data.
        rule(RouteAccess.PUBLIC, "GET", "/api/reading/v1/openapi.json", "/api/reading/v1/docs", "/api/reading/v1/docs/{version}/{asset}")

        // Reading API v1: every role reads its personal library with a key, never a session.
        rule(
            RouteAccess.READER,
            "GET",
            "/api/reading/v1/manga",
            "/api/reading/v1/manga/{libraryId}",
            "/api/reading/v1/manga/{libraryId}/cover",
            "/api/reading/v1/manga/{libraryId}/chapters",
            "/api/reading/v1/chapters/{chapterId}/pages",
            "/api/reading/v1/chapters/{chapterId}/pages/{pageId}",
            authentication = RouteAuthentication.API_KEY,
        )

        // OPDS 1.2 with OPDS-PSE: every role reads its personal library with a key as the Basic password.
        rule(
            RouteAccess.READER,
            "GET",
            "/api/opds/v1.2",
            "/api/opds/v1.2/search",
            "/api/opds/v1.2/library",
            "/api/opds/v1.2/categories",
            "/api/opds/v1.2/categories/{categoryId}",
            "/api/opds/v1.2/history",
            "/api/opds/v1.2/updates",
            "/api/opds/v1.2/works/{libraryId}",
            "/api/opds/v1.2/works/{libraryId}/cover",
            "/api/opds/v1.2/chapters/{chapterId}/file",
            "/api/opds/v1.2/chapters/{chapterId}/versions/{version}/pages/{pageNumber}",
            authentication = RouteAuthentication.OPDS_BASIC,
        )
        // The whole chapter's headers, without its bytes and without marking it read.
        rule(RouteAccess.READER, "HEAD", "/api/opds/v1.2/chapters/{chapterId}/file", authentication = RouteAuthentication.OPDS_BASIC)

        // Own account, the shared library and what every screen depends on.
        rule(RouteAccess.READER, "POST", "/api/auth/logout")
        // The editable pages of "Preferências", each saved for the signed-in account only.
        rule(
            RouteAccess.READER,
            "PUT",
            "/api/me/preferences/pages/interface",
            "/api/me/preferences/pages/library",
            "/api/me/preferences/pages/trackers",
            "/api/me/preferences/pages/api-keys",
        )
        rule(
            RouteAccess.READER,
            "GET",
            "/api/me",
            "/api/me/language",
            "/api/me/nsfw-preference",
            "/api/me/reader-preferences",
            "/api/me/reader-preferences/effective",
            "/api/me/reading-history",
            "/api/me/reading-progress",
            "/api/me/reading-progress/library",
            "/api/me/trackers",
            "/api/me/tracker-links",
            "/api/me/tracker-links/entry",
            "/api/me/webhooks",
            "/api/me/webhooks/{id}",
            "/api/me/webhooks/{id}/deliveries",
            "/api/me/reading-api-keys",
            "/api/me/reading-api-keys/opds-choices",
            "/api/me/opds-status",
            "/api/me/library",
            "/api/me/updates",
            "/api/me/updates/calendar",
            "/api/me/library/eligible",
            "/api/me/library/entries/{id}",
            "/api/me/library/preferences",
            "/api/me/library/filters",
            "/api/me/library/default-categories",
            "/api/me/categories",
        )
        rule(
            RouteAccess.READER,
            "PUT",
            "/api/me/language",
            "/api/me/nsfw-preference",
            "/api/me/password",
            "/api/me/reader-preferences",
            "/api/me/reader-preferences/works",
            "/api/me/reading-progress/position",
            "/api/me/reading-progress/state",
            "/api/me/reading-progress/state/previous",
        )
        rule(
            RouteAccess.READER,
            "POST",
            "/api/me/reading-api-keys",
            "/api/me/reading-progress/complete",
            "/api/me/reading-progress/statuses",
            "/api/reader/close",
            "/api/reader/visits/{visitId}/cancel",
            "/api/me/webhooks",
            "/api/me/webhooks/preview",
            "/api/me/webhooks/{id}/test",
            "/api/me/webhooks/{id}/deliveries/{deliveryId}/resend",
            "/api/me/trackers/{provider}/authorize",
            "/api/me/trackers/{provider}/sign-in",
            "/api/me/trackers/oauth/complete",
            "/api/me/trackers/connections/{id}/test",
            "/api/me/trackers/connections/{id}/search",
            "/api/me/tracker-links/sync",
        )
        rule(
            RouteAccess.READER,
            "PUT",
            "/api/me/trackers/connections/{id}",
            "/api/me/tracker-links",
            "/api/me/tracker-links/entry",
            "/api/me/webhooks/{id}",
            "/api/me/reading-api-keys/{keyId}/opds",
        )
        rule(RouteAccess.READER, "PATCH", "/api/me/reading-api-keys/{keyId}", "/api/me/library/filters")
        rule(
            RouteAccess.READER,
            "DELETE",
            "/api/me/reading-api-keys/{keyId}",
            "/api/reader/readings/{readingId}/images/{index}",
            "/api/me/reader-preferences/works",
            "/api/me/reader-preferences/works/all",
            "/api/me/reading-history",
            "/api/me/reading-history/{libraryId}",
            "/api/me/trackers/connections/{id}",
            "/api/me/tracker-links",
            "/api/me/webhooks/{id}",
        )
        rule(
            RouteAccess.READER,
            "GET",
            "/api/library/{sourceId}/{mangaId}",
            "/api/library/{sourceId}/{mangaId}/cover",
            "/api/library/entries/{id}",
            "/api/library/entries/{id}/cover",
            "/api/library/entries/{id}/chapters/{chapterId}/thumbnail",
            "/api/library/resolve",
            "/api/categories",
            "/api/runtime/compatibility",
            "/api/events",
            // Reading any chapter, and the catalog that leads to it.
            "/api/reader/chapters",
            "/api/reader/readings/{readingId}/images/{index}",
            "/api/reader/verifications/{id}",
            // Which chapters of a work have files, read from local data only.
            "/api/downloaded-chapters",
            // Installed source metadata is also used when reading library works.
            "/api/sources",
        )
        rule(
            RouteAccess.CURATOR,
            "GET",
            "/api/catalog/{sourceId}/{mangaId}/cover",
            "/api/catalog/{sourceId}/{mangaId}/chapters/{chapterId}/thumbnail",
            "/api/sources/{sourceId}/filters",
        )
        rule(
            RouteAccess.CURATOR,
            "POST",
            "/api/catalog/{sourceId}/search",
            "/api/catalog/searches/{requestId}/cancel",
            "/api/catalog/{sourceId}/{mangaId}/details",
        )

        // Library writes, downloads, interventions and the installed sources with their preferences.
        rule(RouteAccess.CURATOR, "GET", "/api/library", "/api/library/entries/{id}/affected-accounts", "/api/library/filters")
        rule(RouteAccess.CURATOR, "PATCH", "/api/library/filters")
        rule(RouteAccess.READER, "POST", "/api/me/library/entries", "/api/me/categories")
        rule(RouteAccess.READER, "DELETE", "/api/me/library/entries/{id}", "/api/me/categories/{id}")
        rule(
            RouteAccess.READER,
            "PUT",
            "/api/me/library/entries/{id}/categories",
            "/api/me/library/preferences",
            "/api/me/library/default-categories",
            "/api/me/categories/{id}",
        )
        rule(
            RouteAccess.CURATOR,
            "PUT",
            "/api/library/{sourceId}/{mangaId}",
            "/api/library/entries/{id}/categories",
            "/api/library/entries/{id}/cover",
            "/api/library/entries/{id}/metadata",
            "/api/library/entries/{id}/nsfw",
            "/api/categories/{id}",
        )
        rule(
            RouteAccess.CURATOR,
            "DELETE",
            "/api/library/{sourceId}/{mangaId}",
            "/api/library/entries/{id}",
            "/api/categories/{id}",
            // Finished jobs leave the history; downloaded chapters stay.
            "/api/downloads/{id}",
            "/api/downloads/history",
            "/api/interventions/history",
        )
        rule(
            RouteAccess.CURATOR,
            "POST",
            "/api/library/{sourceId}/{mangaId}/details",
            "/api/library/entries/{id}/details",
            "/api/library/entries/{id}/cover/refresh",
            "/api/library/entries/{id}/migration/confirm",
            "/api/downloads",
            "/api/downloads/{id}/{action}",
            "/api/downloads/actions",
            // Reads every file of a downloaded chapter from the disk to compare its SHA-256.
            "/api/downloaded-chapters/{downloadId}/verify",
            "/api/interventions/{id}/access",
            "/api/interventions/{id}/cancel",
            "/api/categories",
            "/api/automation/checks/run",
            // Works whose chapter check failed: a new attempt and the cleanup of their list.
            "/api/library/update-errors/retry",
            "/api/library/update-errors/clear",
        )
        rule(
            RouteAccess.CURATOR,
            "GET",
            "/api/library/entries/{id}/migration/targets",
            "/api/downloads",
            "/api/downloads/history",
            "/api/downloads/{id}",
            "/api/downloads/{id}/cover",
            "/api/runtime",
            "/api/library/entries/{id}/check-schedule",
            "/api/library/update-errors",
            "/api/library/update-errors/count",
            "/api/sources/{sourceId}/preferences",
            "/api/source-installations",
            "/api/source-operations",
            "/api/source-operations/{id}",
            DESKTOP_PATH,
        )

        // Chapter import: changes the library's downloads, so curators and administrators only.
        rule(
            RouteAccess.CURATOR,
            "GET",
            "/api/imports/chapters/limits",
            "/api/imports/chapters/queue",
            "/api/imports/chapters/history",
            "/api/imports/chapters/drafts",
            "/api/imports/chapters/works",
            "/api/imports/chapters/works/{libraryId}/chapters",
            "/api/imports/chapters/{sessionId}",
        )
        rule(RouteAccess.CURATOR, "PUT", "/api/imports/chapters/{sessionId}/files")
        rule(
            RouteAccess.CURATOR,
            "POST",
            "/api/imports/chapters",
            "/api/imports/chapters/{sessionId}/analyze",
            "/api/imports/chapters/{sessionId}/items/assign",
            "/api/imports/chapters/{sessionId}/items/accept-suggestions",
            "/api/imports/chapters/{sessionId}/items/clear",
            "/api/imports/chapters/{sessionId}/items/mark",
            "/api/imports/chapters/{sessionId}/items/{itemId}/chapter",
            "/api/imports/chapters/{sessionId}/options",
            "/api/imports/chapters/{sessionId}/confirm",
            "/api/imports/chapters/{sessionId}/discard",
            "/api/imports/chapters/{sessionId}/move",
            "/api/imports/chapters/{sessionId}/pause",
            "/api/imports/chapters/{sessionId}/resume",
            "/api/imports/chapters/{sessionId}/cancel",
            "/api/imports/chapters/{sessionId}/retry",
            "/api/imports/chapters/actions",
        )
        rule(RouteAccess.CURATOR, "DELETE", "/api/imports/chapters/history", "/api/imports/chapters/{sessionId}")

        // Mihon backups: every role imports into and exports its own collection.
        rule(
            RouteAccess.READER,
            "GET",
            "/api/mihon/personal/current",
            "/api/mihon/personal/catalog",
            "/api/mihon/personal/{sessionId}",
            "/api/mihon/export",
            "/api/mihon/export/file",
        )
        rule(
            RouteAccess.READER,
            "POST",
            "/api/mihon/personal",
            "/api/mihon/personal/{sessionId}/works/{key}/target",
            "/api/mihon/personal/{sessionId}/works/{key}/skip",
            "/api/mihon/personal/{sessionId}/works/{key}/links/{provider}/skip",
            "/api/mihon/personal/{sessionId}/resolve",
            "/api/mihon/personal/{sessionId}/credentials/{provider}/validate",
            "/api/mihon/personal/{sessionId}/credentials/{provider}/accept",
            "/api/mihon/personal/{sessionId}/links/apply",
            "/api/mihon/personal/{sessionId}/confirm",
            "/api/mihon/personal/{sessionId}/discard",
        )
        // Importing into the shared catalog, including installing an offer the session suggested.
        rule(RouteAccess.CURATOR, "GET", "/api/mihon/server/current", "/api/mihon/server/{sessionId}")
        rule(
            RouteAccess.CURATOR,
            "POST",
            "/api/mihon/server",
            "/api/mihon/server/{sessionId}/works/{key}/target",
            "/api/mihon/server/{sessionId}/works/{key}/skip",
            "/api/mihon/server/{sessionId}/resolve",
            "/api/mihon/server/{sessionId}/offers/{offerId}/install",
            "/api/mihon/server/{sessionId}/confirm",
            "/api/mihon/server/{sessionId}/discard",
        )

        // Settings, source preferences and identity, repositories, installations, storage, users.
        rule(
            RouteAccess.ADMIN,
            "GET",
            "/api/settings",
            "/api/settings/catalog-cache",
            "/api/settings/challenge-solver",
            "/api/settings/imports",
            "/api/settings/trackers",
            "/api/source-repositories",
            "/api/source-repositories/{id}/index",
            "/api/source-repositories/{id}/authentication",
            "/api/source-catalog",
            "/api/storage",
            "/api/users",
            "/api/admin/webhooks",
            // Library automation is server configuration.
            "/api/automation/checks",
            "/api/automation/checks/runs/{runId}/items",
            "/api/automation/downloads",
            "/api/automation/readahead",
            "/api/automation/removal",
            "/api/automation/repositories",
            "/api/automation/default-categories",
            "/api/settings/work-nsfw",
        )
        rule(
            RouteAccess.ADMIN,
            "PUT",
            "/api/settings",
            "/api/settings/catalog-cache",
            "/api/settings/challenge-solver",
            "/api/settings/imports",
            "/api/settings/trackers/{provider}",
            "/api/sources/{sourceId}/preferences",
            "/api/sessions/{sessionId}/identity",
            "/api/source-repositories/{id}",
            "/api/users/{id}",
            "/api/automation/checks/settings",
            "/api/automation/checks/rule",
            "/api/automation/downloads",
            "/api/automation/readahead",
            "/api/automation/readahead/rule",
            "/api/automation/removal",
            "/api/automation/repositories/settings",
            "/api/automation/default-categories",
            "/api/library/entries/{id}/check-schedule",
            "/api/settings/work-nsfw",
        )
        rule(
            RouteAccess.ADMIN,
            "POST",
            "/api/source-repositories",
            "/api/source-repositories/test",
            "/api/source-repositories/{id}/authentication",
            "/api/source-repositories/{id}/refresh",
            "/api/source-repositories/refresh",
            "/api/automation/repositories/run",
            "/api/source-installations",
            "/api/source-installations/{sourceId}/update",
            "/api/source-installations/{sourceId}/reinstall",
            "/api/source-installations/{sourceId}/uninstall",
            "/api/source-operations/{id}/cancel",
            "/api/storage/covers/delete",
            "/api/storage/thumbnails/delete",
            "/api/storage/chapters/delete",
            "/api/storage/chapters/{downloadId}/delete",
            "/api/users",
            "/api/users/{id}/password",
            "/api/settings/trackers/{provider}/test",
            "/api/settings/work-nsfw/disable-all",
        )
        rule(RouteAccess.ADMIN, "DELETE", "/api/source-repositories/{id}", "/api/users/{id}", "/api/settings/trackers/{provider}")

        // Backups and restore: administrators only.
        rule(RouteAccess.ADMIN, "GET", "/api/backups", "/api/backups/files/{id}")
        rule(RouteAccess.ADMIN, "POST", "/api/backups")
        rule(RouteAccess.ADMIN, "PUT", "/api/backups/settings", "/api/backups/password")
        rule(RouteAccess.ADMIN, "DELETE", "/api/backups/password", "/api/backups/files/{id}")

        // The "Runner" tab: runner settings, restart and releases, administrators only.
        rule(RouteAccess.ADMIN, "GET", "/api/settings/runner", "/api/settings/runner/status", "/api/settings/runner/restart")
        rule(RouteAccess.ADMIN, "PUT", "/api/settings/runner")
        rule(
            RouteAccess.ADMIN,
            "PUT",
            "/api/settings/pages/library",
            "/api/settings/pages/chapter-updates",
            "/api/settings/pages/downloads",
            "/api/settings/pages/catalog",
            "/api/settings/pages/runner",
            "/api/settings/pages/integrations",
            "/api/settings/pages/backup",
        )
        rule(RouteAccess.ADMIN, "GET", "/api/settings/proxies")
        rule(RouteAccess.ADMIN, "PUT", "/api/settings/proxies", "/api/sources/{sourceId}/proxy")
        rule(RouteAccess.ADMIN, "PUT", "/api/sources/{sourceId}/page-delivery")
        rule(RouteAccess.CURATOR, "GET", "/api/sources/{sourceId}/page-delivery")
        rule(RouteAccess.ADMIN, "DELETE", "/api/sources/{sourceId}/proxy")
        // The "Imagens" tab: real-time conversion rules and their limit, administrators only.
        rule(RouteAccess.ADMIN, "GET", "/api/settings/real-time-conversion")
        rule(RouteAccess.ADMIN, "PUT", "/api/settings/real-time-conversion")
        rule(RouteAccess.ADMIN, "POST", "/api/settings/proxies/test", "/api/sources/{sourceId}/proxy/test")
        rule(RouteAccess.CURATOR, "GET", "/api/sources/{sourceId}/proxy")
        rule(
            RouteAccess.ADMIN,
            "POST",
            "/api/settings/runner/restart",
            "/api/settings/runner/releases/check",
            "/api/settings/runner/releases/install",
            "/api/settings/runner/releases/previous",
            "/api/settings/runner/releases/bundled",
        )
        // Bulk maintenance of downloaded chapters (image format and container conversion), administrators only.
        rule(RouteAccess.ADMIN, "GET", "/api/automation/chapter-maintenance")
        rule(
            RouteAccess.ADMIN,
            "POST",
            "/api/automation/chapter-maintenance/image-format",
            "/api/automation/chapter-maintenance/container",
            "/api/automation/chapter-maintenance/cancel",
        )
        // Logs: the in-memory buffer and its size, administrators only.
        rule(RouteAccess.ADMIN, "GET", "/api/logs", "/api/logs/export", "/api/settings/logs")
        rule(RouteAccess.ADMIN, "PUT", "/api/settings/logs")
        rule(RouteAccess.ADMIN, "GET", "/api/settings/opds")
        rule(RouteAccess.ADMIN, "PUT", "/api/settings/opds")
        rule(RouteAccess.ADMIN, "GET", "/api/restore")
        rule(
            RouteAccess.ADMIN,
            "POST",
            "/api/restore",
            "/api/restore/open",
            "/api/restore/sources/review",
            "/api/restore/sources/install",
            "/api/restore/sources/done",
            "/api/restore/works/{libraryId}/source",
            "/api/restore/works/done",
            "/api/restore/downloads/assign",
            "/api/restore/downloads/accept-suggestions",
            "/api/restore/downloads/done",
            "/api/restore/apply",
            "/api/restore/undo",
        )
        rule(RouteAccess.ADMIN, "PUT", "/api/restore/file", "/api/restore/works/{libraryId}", "/api/restore/options")
        rule(RouteAccess.ADMIN, "DELETE", "/api/restore")
    }

    val rules: List<Rule> get() = table

    /**
     * The rule of a request, or `null` when no rule declares it. The most specific matching rule
     * wins, so literal segments such as `/api/library/resolve` take precedence over
     * `{sourceId}/{mangaId}` patterns. HEAD follows GET. [path] holds the segments routing compares,
     * below the deployment prefix.
     */
    fun rule(
        method: String,
        path: List<String>,
    ): Rule? {
        val effective = if (method == "HEAD") "GET" else method
        return table
            .filter { it.method == effective && it.matches(path) }
            .minWithOrNull(compareBy<Rule> { it.variables }.thenByDescending { it.pattern.length })
    }

    /** Access of a request by [rule], or `null` when no rule declares it. */
    fun access(
        method: String,
        path: String,
    ): RouteAccess? = rule(method, routingSegments(path))?.access

    /** How a request authenticates, by the same rule as [access], or `null` when no rule declares it. */
    fun authentication(
        method: String,
        path: String,
    ): RouteAuthentication? = rule(method, routingSegments(path))?.authentication

    /** True when [path] matches [pattern] segment by segment. */
    fun matches(
        pattern: String,
        path: String,
    ): Boolean = matches(pattern, routingSegments(path))

    /** True when the routing segments [path] match [pattern] segment by segment. */
    fun matches(
        pattern: String,
        path: List<String>,
    ): Boolean = Rule("GET", pattern, RouteAccess.READER, RouteAuthentication.SESSION).matches(path)

    /** The methods declared for [path], for the `Allow` header of a `405`; HEAD follows GET. */
    fun methods(path: List<String>): List<String> = table.filter { it.matches(path) }.map { it.method }.distinct()

    /** True when a rule declares exactly this method and pattern (variable names aside). */
    fun declares(
        method: String,
        pattern: String,
    ): Boolean = table.any { it.method == method && normalize(it.pattern) == normalize(pattern) }

    fun normalize(pattern: String): String = pattern.replace(Regex("""\{[^}/]+}|(?<=/)\*(?=/|$)"""), "{}")

    /** The intervention desktop WebSocket, also guarded by its handshake interceptor. */
    const val DESKTOP_PATH = "/api/interventions/{id}/desktop"
}
