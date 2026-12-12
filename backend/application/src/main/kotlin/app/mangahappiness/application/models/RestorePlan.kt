package app.mangahappiness.application.models

/**
 * What applying a restore writes into the prepared copy: the works and their decisions, the
 * reinstalled sources, the outputs that stay (linked, adopted with their pages, or replaced by a new
 * output for a manual assignment) and the outputs to delete after the swap.
 */
data class RestorePlan(
    val works: List<RestoreWork>,
    val installedSources: List<String>,
    val keepDownloads: Boolean,
    val linked: List<RestoreOutput>,
    val adopted: List<RestoreOutput>,
    val reassigned: List<RestoreAdoptedOutput>,
    val deletions: List<String>,
    val report: RestoreReport,
    /** The groups of the file, which the restore replaces; the others stay as they are. */
    val groups: Set<String> = emptySet(),
    val options: RestoreOptions = RestoreOptions(),
    val account: RestoreAccount? = null,
    /** True when the downloads were reviewed (the file has the server library or download records). */
    val downloads: Boolean = true,
    /** The sources the backup lists; with [RestoreOptions.uninstallUnlisted] the others are uninstalled. */
    val listedSources: List<String> = emptyList(),
)
