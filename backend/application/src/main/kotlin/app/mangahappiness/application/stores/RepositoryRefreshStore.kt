package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.source.repository.RepositoryRefreshRun
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshSettings

/** The repository refresh schedule and the summary of its latest finished run, one durable row. */
interface RepositoryRefreshStore {
    fun settings(): RepositoryRefreshSettings

    /** Turning the automatic updates off also forgets the updates still pending. */
    fun saveSettings(value: RepositoryRefreshSettings): RepositoryRefreshSettings

    /** When the last scheduled run started, or null. */
    fun lastScheduledAt(): Long?

    /**
     * Records the start of a scheduled run, before it reads any index. One that also [updates] the
     * installed sources leaves their updates pending until [saveUpdatesPending] says otherwise.
     */
    fun markScheduled(
        at: Long,
        updates: Boolean,
    )

    /** Whether updates of the last run still have to start. */
    fun updatesPending(): Boolean

    fun saveUpdatesPending(pending: Boolean)

    /** The latest finished run, or null. */
    fun latest(): RepositoryRefreshRun?

    fun saveLatest(run: RepositoryRefreshRun)
}
