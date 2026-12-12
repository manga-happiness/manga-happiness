package app.mangahappiness.application.stores

/** Final chapter outputs (folders or CBZ) the application produced in the download directory. */
interface ChapterOutputStore {
    /** Bytes taken by final outputs; staging and processing files are not counted. */
    fun usageBytes(): Long

    /**
     * Deletes the final output at [relativePath] of downloaded chapter [downloadId] and returns the
     * bytes freed. A missing output counts as removed (0 bytes). Throws `FileFailure` when the path is
     * not one of the output layout, the output is reached through a link or its manifest does not name
     * [downloadId], leaving it in place.
     */
    fun removeOutput(
        relativePath: String,
        downloadId: String,
    ): Long
}
