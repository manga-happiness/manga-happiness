package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.stores.TransientCatalogStore
import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogContext
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.CatalogSearch
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.source.session.SourceSession
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Entry-owned references require no unbounded auxiliary identity index. */
class MemoryTransientCatalog(
    private val now: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = 256,
    private val maxBytes: Long = 32L * 1024 * 1024,
    private val maxPending: Int = 16,
) : TransientCatalogStore {
    private data class Key(
        val category: String,
        val source: String,
        val context: String,
        val request: String,
    )

    private data class Entry(
        val value: Any,
        val obtainedAt: Long,
        val weight: Long,
    )

    private class Pending(
        val forced: Boolean,
        val variant: String,
    ) {
        val result = CompletableFuture<Any>()
    }

    private class InterruptedLoad : RuntimeException()

    private val lock = Any()
    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private val pending = mutableMapOf<Key, Pending>()
    private val active = mutableSetOf<Pending>()
    private var settings = CatalogCacheSettings()

    init {
        require(maxEntries > 0 && maxBytes > 0 && maxPending > 0)
    }

    override fun search(
        key: CatalogSearch,
        forceRefresh: Boolean,
        settledSessions: () -> List<SourceSession>,
        load: () -> MangaPage,
    ): MangaPage =
        resolve(
            searchKey(key),
            forceRefresh,
            load,
            settled = { context(key.context.copy(sessions = settledSessions())) },
        ) as MangaPage

    override fun cachedSearch(key: CatalogSearch): MangaPage? =
        synchronized(lock) {
            purge()
            entries[searchKey(key)]?.value as MangaPage?
        }

    override fun details(
        context: CatalogContext,
        identity: MangaIdentity,
        forceRefresh: Boolean,
        publish: (CatalogSnapshot) -> Unit,
        part: CatalogPart,
        settledSessions: () -> List<SourceSession>,
        load: () -> CatalogSnapshot,
    ): CatalogSnapshot {
        require(context.sourceId == identity.sourceId)
        return resolve(
            Key("details", identity.sourceId, context(context), canonical(identity.mangaId)),
            forceRefresh,
            load,
            variant = part.name,
            settled = { context(context.copy(sessions = settledSessions())) },
        ) { publish(it as CatalogSnapshot) } as CatalogSnapshot
    }

    private fun searchKey(key: CatalogSearch) =
        Key("search", key.context.sourceId, context(key.context), canonical(listOf(key.query, key.page, key.filters)))

    override fun manga(
        context: CatalogContext,
        identity: MangaIdentity,
    ): Manga? =
        synchronized(lock) {
            purge()
            val fingerprint = context(context)
            entries.entries.toList().asReversed().firstNotNullOfOrNull { (key, entry) ->
                if (key.source != identity.sourceId || key.context != fingerprint) return@firstNotNullOfOrNull null
                when (val value = entry.value) {
                    is MangaPage -> value.items.firstOrNull { it.reference.id == identity.mangaId }
                    is CatalogSnapshot -> value.details.manga.takeIf { it.reference.id == identity.mangaId }
                    else -> null
                }
            }
        }

    override fun snapshot(
        context: CatalogContext,
        identity: MangaIdentity,
    ): CatalogSnapshot? =
        synchronized(lock) {
            purge()
            entries[Key("details", identity.sourceId, context(context), canonical(identity.mangaId))]?.value as CatalogSnapshot?
        }

    override fun invalidateSource(sourceId: String) {
        synchronized(lock) {
            entries.keys.removeIf { it.source == sourceId }
            pending.keys.removeIf { it.source == sourceId }
        }
    }

    override fun configure(settings: CatalogCacheSettings) {
        synchronized(lock) {
            val changed = mutableSetOf<String>()
            if (this.settings.searchTtlMinutes != settings.searchTtlMinutes) changed += "search"
            if (this.settings.detailsTtlMinutes != settings.detailsTtlMinutes) changed += "details"
            this.settings = settings
            entries.keys.removeIf { it.category in changed }
            pending.keys.removeIf { it.category in changed }
        }
    }

    /**
     * Shares the pending work of [key] and keeps its result under the context [settled] gives once
     * [load] returns, which differs from [key]'s only by sessions the load made known.
     */
    private fun resolve(
        key: Key,
        force: Boolean,
        load: () -> Any,
        variant: String = "ALL",
        settled: () -> String = { key.context },
        publish: (Any) -> Unit = {},
    ): Any {
        while (true) {
            if (Thread.currentThread().isInterrupted) throw SourceFailure("CANCELLED")
            try {
                return resolveOnce(key, force, load, variant, settled, publish)
            } catch (_: InterruptedLoad) {
                // The caller that owned the shared load stopped waiting. The remaining callers can load it.
            }
        }
    }

    private fun resolveOnce(
        key: Key,
        force: Boolean,
        load: () -> Any,
        variant: String,
        settled: () -> String,
        publish: (Any) -> Unit,
    ): Any {
        val work: Pending
        val owner: Boolean
        synchronized(lock) {
            purge()
            val existing = pending[key]
            if (existing != null && existing.variant == variant && (!force || existing.forced)) {
                work = existing
                owner = false
            } else {
                if (!force) entries[key]?.let { return it.value }
                if ((key.source.length.toLong() + key.context.length + key.request.length) * 2 > 65_536) {
                    throw SourceFailure("CATALOG_CAPACITY", true)
                }
                if (active.size >= maxPending) throw SourceFailure("CATALOG_CAPACITY", true)
                work = Pending(force, variant)
                active += work
                pending[key] = work
                entries.remove(key)
                owner = true
            }
        }
        if (!owner) {
            return try {
                work.result.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw SourceFailure("CANCELLED")
            } catch (error: ExecutionException) {
                throw error.cause ?: error
            }
        }
        var failure: Throwable? = null
        try {
            val value = load()
            val stored = key.copy(context = settled())
            val weight =
                CatalogJson
                    .encodeCached(value)
                    .toByteArray(Charsets.UTF_8)
                    .size
                    .toLong() +
                    (stored.source.length + stored.context.length + stored.request.length).toLong() * 2 + 256
            synchronized(lock) {
                if (pending[key] !== work) throw SourceFailure("CATALOG_SUPERSEDED", true)
                if (weight > maxBytes) throw SourceFailure("CATALOG_CAPACITY", true)
                purge()
                entries.remove(stored)
                while (entries.size >= maxEntries || entries.values.sumOf { it.weight } > maxBytes - weight) {
                    entries.remove(entries.keys.first())
                }
                publish(value)
                entries[stored] = Entry(value, if (value is CatalogSnapshot) value.obtainedAt else now(), weight)
                work.result.complete(value)
            }
            return value
        } catch (error: Throwable) {
            failure = if (Thread.currentThread().isInterrupted) InterruptedLoad() else error
            throw error
        } finally {
            synchronized(lock) {
                if (pending[key] === work) pending.remove(key)
                active.remove(work)
                failure?.let(work.result::completeExceptionally)
            }
        }
    }

    private fun purge() {
        val time = now()
        entries.entries.removeIf { (key, entry) ->
            val minutes = if (key.category == "search") settings.searchTtlMinutes else settings.detailsTtlMinutes
            time >= entry.obtainedAt && time - entry.obtainedAt >= minutes * 60_000
        }
    }

    /**
     * What makes cached results reusable: the installed revision, the preferences and each session's
     * identity (id and generation). A session's revision and status change with every cookie update or
     * challenge inside the same identity, such as while reading online, and keep its references valid;
     * a new session or generation starts a new identity and isolates the results.
     */
    private fun context(value: CatalogContext): String =
        canonical(
            listOf(
                value.sourceRevision,
                value.preferences,
                value.sessions
                    .sortedBy {
                        it.id
                    }.map { listOf(it.id, it.generation) },
            ),
        )

    private fun canonical(value: Any?): String =
        when (value) {
            is Map<*, *> -> {
                value.entries.sortedBy { it.key.toString() }.joinToString(",", "{", "}") {
                    canonical(it.key.toString()) + ":" +
                        canonical(it.value)
                }
            }

            is List<*> -> {
                value.joinToString(",", "[", "]") { canonical(it) }
            }

            null -> {
                "null"
            }

            else -> {
                CatalogJson.encode(value)
            }
        }
}
