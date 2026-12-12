package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.source.repository.RepositoryRefreshRun
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshSettings

/** The repository refresh schedule and the summary of its latest finished run, one durable row. */
interface RepositoryRefreshStore {
    fun settings(): RepositoryRefreshSettings

    fun saveSettings(value: RepositoryRefreshSettings): RepositoryRefreshSettings

    /** When the last scheduled run started, or null. */
    fun lastScheduledAt(): Long?

    /** Records the start of a scheduled run, before it reads any index. */
    fun markScheduled(at: Long)

    /** The latest finished run, or null. */
    fun latest(): RepositoryRefreshRun?

    fun saveLatest(run: RepositoryRefreshRun)
}
