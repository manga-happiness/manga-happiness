package app.mangahappiness.application.ports

/** Read-only view of the download processing worker, for background work that yields to it. */
fun interface DownloadProcessingActivity {
    /** Whether a downloaded chapter is being processed (its output built) right now. */
    fun busy(): Boolean
}
