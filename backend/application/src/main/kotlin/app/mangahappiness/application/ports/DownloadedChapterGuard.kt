package app.mangahappiness.application.ports

/**
 * Serializes, per downloaded chapter id, the operations that replace or delete the output of a
 * downloaded chapter. The application is single-instance, so the guard lives in memory and is
 * shared by every such path of the process.
 *
 * Invariants the holders keep:
 * - The output rewrite ([ChapterOutputRewrite]) holds the guard of its chapter only while it
 *   re-reads the record, checks that the output is still the one it started from and swaps the new
 *   output in; never while images are transformed.
 * - Every deletion of an output file of a downloaded chapter (manual or bulk deletion, automatic
 *   removal, recorded output removals, removal of a work, an adoption's unregistered output) holds
 *   the guard of that id around the deletion, and a deletion of files followed by the deletion of
 *   the record holds it across both.
 * - An adoption that replaces downloaded chapters holds the guards of the chapters it replaces
 *   while it registers the new one.
 *
 * So a rewrite never swaps an output in after its files were deleted or its record replaced, and a
 * deletion waits at most for the swap in progress. [locked] is reentrant for the holding thread and
 * takes several ids in one fixed order; a holder never waits for another id while it holds one, so
 * the guard cannot deadlock. Holders never run network, runner, image-engine or long file work
 * other than the guarded deletion or swap itself.
 */
interface DownloadedChapterGuard {
    /** Runs [action] while this thread holds the guard of every id in [ids], waiting for other holders. */
    fun <T> locked(
        ids: Collection<String>,
        action: () -> T,
    ): T

    /** Runs [action] while this thread holds the guard of [id]. */
    fun <T> locked(
        id: String,
        action: () -> T,
    ): T = locked(listOf(id), action)
}
