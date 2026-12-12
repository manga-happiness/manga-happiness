package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.stores.RepositoryHeaderStore
import java.util.concurrent.ConcurrentHashMap

/** Repository headers kept in memory for tests, validated on every read and write like the encrypted store. */
internal class MemoryRepositoryHeaderStore(
    private val validate: (List<RepositoryHeader>) -> List<RepositoryHeader>,
) : RepositoryHeaderStore {
    private val values = ConcurrentHashMap<String, List<RepositoryHeader>>()

    override fun headers(url: String): List<RepositoryHeader> = validate(values[url].orEmpty())

    override fun replace(
        url: String,
        headers: List<RepositoryHeader>,
    ) {
        val valid = validate(headers)
        if (valid.isEmpty()) values.remove(url) else values[url] = valid
    }
}
