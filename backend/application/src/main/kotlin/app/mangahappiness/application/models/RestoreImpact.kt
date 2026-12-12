package app.mangahappiness.application.models

/**
 * What applying a restore removes outside the groups it replaces, simulated on a recent copy of the
 * live database: the rows deleted with their parents, per group kept, the user sessions that end,
 * whether an enabled [administrator] is left (applying is refused otherwise) and the default
 * categories dropped because the result has no category with their name (server ones by name,
 * personal ones as `username: name`).
 */
data class RestoreImpact(
    val removed: Map<String, Long>,
    val sessionsEnding: Long,
    val administrator: Boolean = true,
    val serverDefaultsDiscarded: List<String> = emptyList(),
    val personalDefaultsDiscarded: List<String> = emptyList(),
)
