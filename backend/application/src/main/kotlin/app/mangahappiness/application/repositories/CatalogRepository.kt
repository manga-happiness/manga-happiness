package app.mangahappiness.application.repositories

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails

interface CatalogRepository {
    fun saveManga(manga: Manga)

    fun saveDetails(details: MangaDetails)

    fun chapter(
        sourceId: String,
        mangaId: String,
        chapterId: String,
    ): Chapter?

    fun manga(
        sourceId: String,
        id: String,
    ): Manga?
}
