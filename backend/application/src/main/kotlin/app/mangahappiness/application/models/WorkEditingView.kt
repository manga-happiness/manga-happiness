package app.mangahappiness.application.models

import app.mangahappiness.domain.models.library.WorkMetadata

/** What curators see of a library work besides what it shows: the source's values and what people chose. */
data class WorkEditingView(
    val metadata: WorkMetadata,
    /** The work has a stored cover, which a migration can keep. */
    val coverStored: Boolean,
    /** A person uploaded the cover or kept it in a migration. */
    val coverChosen: Boolean,
)
