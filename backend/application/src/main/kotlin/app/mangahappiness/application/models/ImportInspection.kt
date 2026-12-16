package app.mangahappiness.application.models

import app.mangahappiness.domain.models.imports.ImportedChapterIdentity

/**
 * What an item holds, read without decoding images: how many images it has, why it cannot be
 * imported (a typed reason), the identity of a platform manifest whose checksums match and the
 * `Series`, `Number` and `Title` of a `ComicInfo.xml`.
 */
data class ImportInspection(
    val imageCount: Int,
    val invalidReason: String? = null,
    val identity: ImportedChapterIdentity? = null,
    val comicSeries: String? = null,
    val comicNumber: String? = null,
    val comicTitle: String? = null,
)
