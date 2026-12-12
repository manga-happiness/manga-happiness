package app.mangahappiness.application.models

/**
 * A durable restore session, kept in the restore work folder and never in the database it replaces.
 * It survives closing the browser; the interface resumes it at [step].
 */
data class RestoreSession(
    val id: String,
    val step: RestoreStep,
    val keepDownloads: Boolean,
    val createdAt: Long,
    val header: RestoreFileHeader? = null,
    val counts: Map<String, Long> = emptyMap(),
    val pending: List<String> = emptyList(),
    val sources: List<RestoreSource> = emptyList(),
    val works: List<RestoreWork> = emptyList(),
    val jobs: List<RestoreJobRecord> = emptyList(),
    val outputs: List<RestoreOutput> = emptyList(),
    val report: RestoreReport? = null,
    /** The public id of the administrator who started the session. */
    val restorerId: String? = null,
    val account: RestoreAccount? = null,
    val options: RestoreOptions = RestoreOptions(),
    /** What applying removes outside the replaced groups, computed on entering the confirmation. */
    val impact: RestoreImpact? = null,
    /** The live server library when the session was analysed, to tell the works a restore removes. */
    val liveWorks: List<RestoreLiveWork> = emptyList(),
) {
    /** The groups the file contains, which the restore replaces. */
    val groups: Set<String> get() = header?.groups.orEmpty().toSet()

    fun has(group: String): Boolean = group in groups
}
