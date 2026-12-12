package app.mangahappiness.domain.models.source

data class AvailableSource(
    val descriptor: SourceDescriptor,
    val manifestVersion: Long,
    val packageVersion: Long,
    val hash: String,
    val bytes: Long,
    val compatible: Boolean,
    val compatibilityError: String?,
    val newerThanInstalled: Boolean,
    val reference: SourcePackageReference,
    val nsfw: Boolean = false,
)
