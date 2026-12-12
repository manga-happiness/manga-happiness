package app.mangahappiness.infrastructure.runtime.releases

import java.net.URI

/** A release of the origin with its `runner-release.json` asset and its other assets by name. */
data class PublishedRunnerRelease(
    val tag: String,
    val manifest: URI,
    val assets: Map<String, URI>,
)
