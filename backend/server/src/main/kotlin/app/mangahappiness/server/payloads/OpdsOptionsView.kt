package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.apikey.CbzMediaType
import app.mangahappiness.domain.models.apikey.OpdsAutomation
import app.mangahappiness.domain.models.apikey.OpdsKeyOptions
import kotlinx.serialization.Serializable

/** The OPDS options of a key; automations by their wire names. */
@Serializable
data class OpdsOptionsView(
    val recordProgress: Boolean,
    val markReadOnDownload: Boolean,
    val titleState: Boolean,
    val cbzMediaType: String,
    val automations: List<String>,
) {
    fun options() =
        OpdsKeyOptions(
            recordProgress,
            markReadOnDownload,
            titleState,
            CbzMediaType.fromWire(cbzMediaType),
            automations.mapTo(linkedSetOf(), OpdsAutomation::fromWire),
        )

    companion object {
        fun of(options: OpdsKeyOptions) =
            OpdsOptionsView(
                options.recordProgress,
                options.markReadOnDownload,
                options.titleState,
                options.cbzMediaType.wire,
                options.automations.map { it.wire }.sorted(),
            )
    }
}
