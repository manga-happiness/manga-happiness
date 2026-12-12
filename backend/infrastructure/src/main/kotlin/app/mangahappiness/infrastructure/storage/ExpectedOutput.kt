package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.download.OutputOptions

/**
 * What a final output must agree with: its downloaded chapter [id], [identity] and format and, when
 * known (at promotion), the [options] and the [sourceChecksums] of the staged source pages.
 */
internal class ExpectedOutput(
    val id: String,
    val identity: ManifestIdentity.Identity,
    val cbz: Boolean,
    val options: OutputOptions? = null,
    val sourceChecksums: List<String>? = null,
)
