package app.mangahappiness.application.models

/**
 * What a restore did: sources installed and not (with reasons), works restored and left out, reading
 * progress without a matching chapter, downloads linked and deleted, the configuration pending
 * because the backup had no secret for it, the groups replaced and kept, what was deleted with its
 * parents, the sessions that ended, the sources uninstalled and the default categories dropped.
 */
data class RestoreReport(
    val appliedAt: Long,
    val sourcesInstalled: List<String>,
    val sourcesFailed: List<RestoreSource>,
    val worksRestored: List<String>,
    val worksSkipped: List<String>,
    val unmatchedProgress: List<String>,
    val downloadsLinked: Int,
    val downloadsDeleted: Int,
    val pending: List<String>,
    val undone: Boolean = false,
    val groupsReplaced: List<String> = emptyList(),
    val groupsKept: List<String> = emptyList(),
    /** Rows deleted with their parents in the groups kept, per group. */
    val removed: Map<String, Long> = emptyMap(),
    val sessionsEnded: Long = 0,
    val sourcesUninstalled: List<String> = emptyList(),
    /** Default server categories dropped for lack of a restored category with their name. */
    val serverDefaultsDiscarded: List<String> = emptyList(),
    /** Default personal categories dropped the same way, as `username: name`. */
    val personalDefaultsDiscarded: List<String> = emptyList(),
)
