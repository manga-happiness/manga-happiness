package app.mangahappiness.application

/** Tells administrators' screens that backups or their schedule changed. */
fun interface BackupChanges {
    fun changed()
}
