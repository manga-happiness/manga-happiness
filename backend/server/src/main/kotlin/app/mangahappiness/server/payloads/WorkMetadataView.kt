package app.mangahappiness.server.payloads

import app.mangahappiness.application.models.WorkEditingView
import app.mangahappiness.domain.models.user.UserRole
import kotlinx.serialization.Serializable

/** The source's values of a library work, what people chose instead and the revision an edit sends back. */
@Serializable
data class WorkMetadataView(
    val revision: Long,
    val sourceTitle: String,
    val sourceDescription: String?,
    val titleChosen: Boolean,
    val descriptionChosen: Boolean,
    val coverStored: Boolean,
    val coverChosen: Boolean,
) {
    companion object {
        /** Only curators and administrators receive it. */
        fun of(
            value: WorkEditingView?,
            role: UserRole,
        ): WorkMetadataView? =
            value?.takeIf { role != UserRole.READER }?.let {
                WorkMetadataView(
                    it.metadata.revision,
                    it.metadata.sourceTitle,
                    it.metadata.sourceDescription,
                    it.metadata.titleChosen,
                    it.metadata.descriptionChosen,
                    it.coverStored,
                    it.coverChosen,
                )
            }
    }
}
