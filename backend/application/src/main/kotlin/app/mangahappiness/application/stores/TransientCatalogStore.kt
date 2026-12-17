package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogContext
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.CatalogSearch
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.source.session.SourceSession

/**
 * Owns bounded retention, in-flight sharing and publication ordering, without durable writes.
 *
 * A request is looked up and shared under its context, but a loaded result is kept under the
 * sessions [search] and [details] read from `settledSessions` once the load returns: the runner
 * opens a source's session on its first operation, so the context read before that operation may
 * not know the session that answered it yet.
 */
interface TransientCatalogStore {
    fun search(
        key: CatalogSearch,
        forceRefresh: Boolean = false,
        settledSessions: () -> List<SourceSession> = { key.context.sessions },
        load: () -> MangaPage,
    ): MangaPage

    /** The kept result of [key], without loading or sharing a pending one. */
    fun cachedSearch(key: CatalogSearch): MangaPage?

    fun details(
        context: CatalogContext,
        identity: MangaIdentity,
        forceRefresh: Boolean = false,
        publish: (CatalogSnapshot) -> Unit = {},
        part: CatalogPart = CatalogPart.ALL,
        settledSessions: () -> List<SourceSession> = { context.sessions },
        load: () -> CatalogSnapshot,
    ): CatalogSnapshot

    fun manga(
        context: CatalogContext,
        identity: MangaIdentity,
    ): Manga?

    fun snapshot(
        context: CatalogContext,
        identity: MangaIdentity,
    ): CatalogSnapshot?

    fun invalidateSource(sourceId: String)

    fun configure(settings: CatalogCacheSettings)
}
