package app.mangahappiness.domain.models.runner

/**
 * Why a runner release cannot be used here: a stable [code] the interface translates, with the
 * installed source that blocks it ([sourceId], [sourceName]) or the engine [required] when relevant.
 */
data class RunnerIneligibility(
    val code: String,
    val sourceId: String? = null,
    val sourceName: String? = null,
    val required: String? = null,
) {
    companion object {
        /** The release declares no contract level this backend speaks. */
        const val CONTRACT = "RUNNER_CONTRACT"

        /** The image's Node does not satisfy the release. */
        const val NODE = "RUNNER_NODE"

        /** The image's Chromium is older than the release needs. */
        const val CHROMIUM = "RUNNER_CHROMIUM"

        /** The image's impit, the network client of sources, does not satisfy the release. */
        const val IMPIT = "RUNNER_IMPIT"

        /** An installed source uses a manifest version the release no longer supports. */
        const val MANIFEST_VERSION = "RUNNER_MANIFEST_VERSION"

        /** The image does not declare its engines, so no release can be checked against them. */
        const val ENGINES_UNKNOWN = "RUNNER_ENGINES_UNKNOWN"

        /** The release was rolled back after failing to start. */
        const val REJECTED = "RUNNER_REJECTED"

        /** The published manifest is not signed by the key of this image. */
        const val INVALID_SIGNATURE = "RUNNER_INVALID_SIGNATURE"
    }
}
