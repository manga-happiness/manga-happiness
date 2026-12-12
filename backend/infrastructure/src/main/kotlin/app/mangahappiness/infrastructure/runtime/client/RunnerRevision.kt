package app.mangahappiness.infrastructure.runtime.client

import kotlinx.serialization.json.JsonObject

/** What `load-revision` needs to load one installed revision from the package store. */
data class RunnerRevision(
    val sourceId: String,
    val revision: String,
    val hash: String,
    val packageVersion: Long,
    val manifest: JsonObject,
) {
    /** Identity of the loaded revision within a generation. */
    val key: String get() = "$revision/$hash"
}
