package app.mangahappiness.application.models

/**
 * What a chapter completed through OPDS may trigger, as the key chose: the automatic removal after
 * reading ([removal]) and the send to the tracker connections in [trackerConnections] (by id).
 */
data class OpdsCompletion(
    val removal: Boolean,
    val trackerConnections: Set<String>,
)
