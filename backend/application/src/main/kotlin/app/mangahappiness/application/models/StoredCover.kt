package app.mangahappiness.application.models

/** Metadata of the locally stored cover of a library entry; the file is addressed by [sha256]. */
data class StoredCover(
    val libraryId: String,
    val sha256: String,
    val contentType: String,
    val bytes: Long,
    val sourceCoverUrl: String?,
    val storedAt: Long,
    /** A person uploaded it or kept it in a migration, so a change at the source never replaces it. */
    val chosen: Boolean = false,
) {
    /** Short content version published in cover URLs so a replaced cover gets a new address. */
    val version: String get() = sha256.take(12)
}
