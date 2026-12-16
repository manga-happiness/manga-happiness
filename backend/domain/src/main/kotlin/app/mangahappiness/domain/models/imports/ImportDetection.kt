package app.mangahappiness.domain.models.imports

/**
 * What the analysis read from an item without decoding images: the [identity] of a valid platform
 * manifest, the `Series` and `Number` of a `ComicInfo.xml`, the work title of a Mihon download
 * folder, the [chapterName] the number is recognized from (the Mihon chapter or the item name) and
 * the `Title` of the `ComicInfo.xml` ([comicTitle]), the chapter's own title.
 */
data class ImportDetection(
    val identity: ImportedChapterIdentity? = null,
    val comicSeries: String? = null,
    val comicNumber: String? = null,
    val folderTitle: String? = null,
    val chapterName: String,
    val comicTitle: String? = null,
)
