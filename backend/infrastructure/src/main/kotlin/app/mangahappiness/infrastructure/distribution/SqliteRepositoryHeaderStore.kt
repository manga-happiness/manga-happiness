package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.stores.RepositoryHeaderStore

/** Repository headers kept encrypted in business SQLite and validated on every read and write. */
class SqliteRepositoryHeaderStore(
    private val records: RepositoryHeaderRecords,
    private val validate: (List<RepositoryHeader>) -> List<RepositoryHeader>,
) : RepositoryHeaderStore {
    override fun headers(url: String): List<RepositoryHeader> = validate(records.headers(url))

    override fun replace(
        url: String,
        headers: List<RepositoryHeader>,
    ) = records.replace(url, validate(headers))
}
