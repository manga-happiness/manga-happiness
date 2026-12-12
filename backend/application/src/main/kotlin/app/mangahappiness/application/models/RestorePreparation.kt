package app.mangahappiness.application.models

/**
 * The analysis of a prepared backup copy: the referenced sources, the works of the resulting library
 * with their chapters (the backup's when it has the server library, else the live ones, which stay),
 * the download records of the result, the row counts per group, the configuration that will be
 * pending because the backup has no secret for it, the restoring administrator's account against the
 * file and the live library.
 */
data class RestorePreparation(
    val sources: List<BackupSourceReference>,
    val works: List<RestoreWork>,
    val jobs: List<RestoreJobRecord>,
    val counts: Map<String, Long>,
    val pending: List<String>,
    val account: RestoreAccount? = null,
    val liveWorks: List<RestoreLiveWork> = emptyList(),
)
