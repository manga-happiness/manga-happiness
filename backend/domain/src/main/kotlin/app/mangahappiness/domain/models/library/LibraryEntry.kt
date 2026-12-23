package app.mangahappiness.domain.models.library

import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.MangaIdentity

data class LibraryEntry(
    val identity: MangaIdentity,
    val snapshot: CatalogSnapshot,
    val addedAt: Long,
    /** A new, never reused token for every removal/reinsertion cycle. */
    val membershipRevision: String,
    val libraryId: String = "lib-$membershipRevision",
    val binding: MangaIdentity? = identity,
    val bindingRevision: Long = 1,
    val sourceRevision: String? = snapshot.details.sourceRevision,
    /**
     * Every chapter the work has listed, unavailable and superseded ones included, in source
     * order. The snapshot lists the same chapters without the superseded ones.
     */
    val chapters: List<LibraryChapter> = snapshot.details.chapters.map { LibraryChapter(it, snapshot.obtainedAt, snapshot.obtainedAt) },
    /** The work's own NSFW classification. */
    val nsfw: WorkNsfw = WorkNsfw.INHERIT,
    /** What the installed source of the binding declares; null without a binding or an installed source. */
    val sourceNsfw: Boolean? = null,
    /** The source's own values, what a person chose instead and the alternative names. */
    val metadata: WorkMetadata = WorkMetadata.of(snapshot.details.manga),
) {
    val canonicalSourceId: String get() = binding?.sourceId ?: "unknown"

    /**
     * The snapshot as the source gives it right now: its own title and description, and only the
     * chapters available at the source. Source refreshes start from it, so what they store again
     * never takes a value a person chose for the source's.
     */
    val sourceSnapshot: CatalogSnapshot
        get() =
            snapshot.copy(
                details =
                    snapshot.details.copy(
                        manga =
                            snapshot.details.manga.copy(
                                title = metadata.sourceTitle,
                                description = metadata.sourceDescription,
                                sourceTitle = null,
                            ),
                        chapters = chapters.filter { it.availableAtSource && !it.superseded }.map { it.chapter },
                    ),
            )

    /** The durable state of a listed chapter, or null when the work never listed it. */
    fun chapter(chapterId: String): LibraryChapter? = chapters.firstOrNull { it.id == chapterId }

    /** Whether the chapter is listed by the source right now; chapters the work never listed are not. */
    fun availableAtSource(chapterId: String): Boolean = chapter(chapterId)?.availableAtSource == true

    init {
        require(identity.sourceId == snapshot.details.manga.reference.sourceId)
        require(identity.mangaId == snapshot.details.manga.reference.id)
        require(membershipRevision.isNotBlank())
    }
}
