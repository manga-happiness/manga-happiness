package app.mangahappiness.application.models

import app.mangahappiness.domain.models.catalog.MangaIdentity

/**
 * The works that have downloaded chapters, from the records alone: the library entries linked
 * downloaded chapters name, and the source works of those without a link.
 */
data class DownloadedWorks(
    val linked: Set<String>,
    val unlinked: Set<MangaIdentity>,
)
