package app.mangahappiness.application.models

/**
 * Another import of the queue that also imports the chapter of a reviewed item: its session, the
 * username of its owner and its place in the queue, counted from 1 in the order the queue shows.
 */
data class ImportElsewhere(
    val sessionId: String,
    val ownerName: String?,
    val position: Int,
)
