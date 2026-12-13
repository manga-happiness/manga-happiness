package app.mangahappiness.domain.models.runner

/**
 * The `runner-release.json` of a published runner release: its [version], the contract levels and
 * source manifest versions it speaks, the engines it needs (`>=` ranges) and its archive. [impit] is
 * the range of the image's network client a release needs, absent in releases older than that client.
 */
data class RunnerReleaseManifest(
    val version: RunnerVersion,
    val contract: List<String>,
    val manifestVersions: List<Long>,
    val node: RunnerVersionRange,
    val chromium: RunnerVersionRange,
    val archive: String,
    val sha256: String,
    val bytes: Long,
    val impit: RunnerVersionRange? = null,
)
