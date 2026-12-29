package app.mangahappiness.application.models

/**
 * What an automatic update pass did: how many updates it [started], and whether some source is
 * still [waiting] for its downloads to end.
 */
data class AutomaticSourceUpdates(
    val started: Int,
    val waiting: Boolean,
)
