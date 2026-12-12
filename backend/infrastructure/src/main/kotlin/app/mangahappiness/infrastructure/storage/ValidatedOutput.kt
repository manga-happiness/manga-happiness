package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ChapterOutput
import kotlinx.serialization.json.JsonObject

/**
 * An output that passed [ChapterOutputFiles.validate]: the exact [manifestBytes] that were checked,
 * the [manifest] they hold, its [files] in order and the [output] summary.
 */
internal class ValidatedOutput(
    val manifestBytes: ByteArray,
    val manifest: JsonObject,
    val files: List<ManifestFile>,
    val output: ChapterOutput,
)
