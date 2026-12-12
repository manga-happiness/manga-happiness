package app.mangahappiness.application

/** Invalidates public source metadata after a durable state change; never carries credentials. */
fun interface SourceManagementChanges {
    fun changed()
}
