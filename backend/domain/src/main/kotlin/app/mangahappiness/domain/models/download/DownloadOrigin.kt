package app.mangahappiness.domain.models.download

/** What produced the files of a downloaded chapter. */
enum class DownloadOrigin {
    /** A download job of the queue. */
    DOWNLOADED,

    /** The explicit chapter import, from files the platform validated and copied. */
    IMPORTED,

    /** A restore that found the output in the download folder without a record in the backup. */
    RESTORED,
}
