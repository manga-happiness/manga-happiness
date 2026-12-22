package app.mangahappiness.application.models

/**
 * A chapter of a work's details. [sourceId] and [mangaId] are the chapter's own identity, which
 * the reader opens even when the work is detached from its source; [downloaded] says that a
 * downloaded chapter exists for the chapter (in a library work, for its chapter key, of
 * any version) and [downloadedPreviousVersion] that the download the reader opens is of a previous
 * version, so a curator may still download this one. [readingOrder] is its zero-based position in
 * the reader. In a library work, [availableAtSource] says whether the source still lists the
 * chapter and [replaced] lists the chapters this one replaced as a repost. Current chapters with the
 * same canonical number are one row: this one is the variant shown, [variants] the others, and
 * [latestVersionId] the variant "Baixar versão mais atual" downloads; [downloadedPreviousVersion]
 * also says that the download read is of a variant that is not the latest. [downloadId] names the
 * downloaded chapter read, for deleting its files. A [local] chapter was created by a chapter
 * import because the source does not list it: it is read only from its download. [thumbnailUrl] is the
 * relative link of the chapter's thumbnail, versioned by content when a copy is stored, absent without one.
 */
data class ChapterView(
    val id: String,
    val name: String,
    val number: String?,
    val uploadedAt: String?,
    val url: String?,
    val readingOrder: Int,
    val sourceId: String? = null,
    val mangaId: String? = null,
    val downloaded: Boolean = false,
    val availableAtSource: Boolean = true,
    val replaced: List<ReplacedChapterView> = emptyList(),
    val downloadedPreviousVersion: Boolean = false,
    val latestVersionId: String? = null,
    val variants: List<ReplacedChapterView> = emptyList(),
    val downloadId: String? = null,
    val local: Boolean = false,
    val thumbnailUrl: String? = null,
)
