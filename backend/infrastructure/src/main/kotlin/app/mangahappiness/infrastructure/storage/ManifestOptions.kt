package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.domain.models.download.OutputOptions
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The `options` object of a final output manifest (version 1): the [OutputOptions] the output was
 * written with, under their field names and in this order. `saveAsCbz` is the output's format,
 * which the validation of an output checks; it is the only option that changes after promotion,
 * when the output moves between a folder and a CBZ.
 */
internal object ManifestOptions {
    const val FIELD = "options"
    private const val SAVE_AS_CBZ = "saveAsCbz"

    /** The manifest `options` object of [options]. */
    fun element(options: OutputOptions): JsonObject =
        JsonObject(
            linkedMapOf(
                SAVE_AS_CBZ to JsonPrimitive(options.saveAsCbz),
                "splitTallImages" to JsonPrimitive(options.splitTallImages),
                "splitTargetHeightPx" to JsonPrimitive(options.splitTargetHeightPx),
            ),
        )

    /**
     * [manifest] with `options.saveAsCbz` set to [cbz] and everything else as it was, fields in their
     * order. A manifest whose `options` is not an object with a `saveAsCbz` flag is refused with
     * `INVALID_OUTPUT_MANIFEST`.
     */
    fun withSaveAsCbz(
        manifest: JsonObject,
        cbz: Boolean,
    ): JsonObject {
        val options = manifest[FIELD] as? JsonObject
        if (options == null || !options[SAVE_AS_CBZ].isFlag()) throw FileFailure("INVALID_OUTPUT_MANIFEST")
        val changed = JsonObject(options.mapValues { (key, value) -> if (key == SAVE_AS_CBZ) JsonPrimitive(cbz) else value })
        return JsonObject(manifest.mapValues { (key, value) -> if (key == FIELD) changed else value })
    }
}
