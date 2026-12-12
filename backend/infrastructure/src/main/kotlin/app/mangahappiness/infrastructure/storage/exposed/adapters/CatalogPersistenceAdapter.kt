package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.repositories.CatalogRepository
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.services.ChapterCommentsBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.storage.elements
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MangasTable
import app.mangahappiness.infrastructure.storage.scalar
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class CatalogPersistenceAdapter(
    private val db: BusinessDatabase,
) : CatalogRepository {
    override fun saveManga(manga: Manga) = db.write { save(manga) }

    override fun saveDetails(details: MangaDetails) {
        val reference = details.manga.reference
        require(details.chapters.all { it.reference.sourceId == reference.sourceId && it.mangaId == reference.id })
        require(details.chapters.distinctBy { it.reference.id }.size == details.chapters.size)
        db.write {
            save(details.manga)
            ChaptersTable.deleteWhere { (ChaptersTable.sourceId eq reference.sourceId) and (ChaptersTable.mangaId eq reference.id) }
            ChaptersTable.batchInsert(details.chapters, shouldReturnGeneratedValues = false) { chapter ->
                this[ChaptersTable.sourceId] = reference.sourceId
                this[ChaptersTable.mangaId] = reference.id
                this[ChaptersTable.externalId] = chapter.reference.id
                this[ChaptersTable.referenceJson] = chapter.reference.json
                this[ChaptersTable.name] = chapter.name
                this[ChaptersTable.number] = chapter.number
                this[ChaptersTable.uploadedAt] = chapter.uploadedAt
                this[ChaptersTable.commentsUrl] = chapter.commentsUrl
            }
        }
    }

    override fun chapter(
        sourceId: String,
        mangaId: String,
        chapterId: String,
    ): Chapter? =
        db.read {
            ChaptersTable
                .selectAll()
                .where {
                    (ChaptersTable.sourceId eq sourceId) and (ChaptersTable.mangaId eq mangaId) and (ChaptersTable.externalId eq chapterId)
                }.singleOrNull()
                ?.let {
                    Chapter(
                        storedReference(sourceId, chapterId, it[ChaptersTable.referenceJson]),
                        mangaId,
                        it[ChaptersTable.name],
                        it[ChaptersTable.number],
                        it[ChaptersTable.uploadedAt],
                        ChapterCommentsBusinessService.publicUrl(it[ChaptersTable.commentsUrl]),
                    )
                }
        }

    override fun manga(
        sourceId: String,
        id: String,
    ): Manga? =
        db.read {
            mangaRow(sourceId, id)?.let {
                val genres =
                    JsonValues
                        .parse(it[MangasTable.genresJson])
                        .elements()
                        .map(::scalar)
                Manga(
                    storedReference(sourceId, id, it[MangasTable.referenceJson]),
                    it[MangasTable.title],
                    it[MangasTable.coverUrl],
                    it[MangasTable.description],
                    genres,
                )
            }
        }

    /** Inserts [manga], or replaces the whole row it already has. */
    private fun save(manga: Manga) {
        val existing = mangaRow(manga.reference.sourceId, manga.reference.id)
        if (existing == null) {
            MangasTable.insert { writeManga(it, manga) }
        } else {
            MangasTable.update({ MangasTable.id eq existing[MangasTable.id] }) { writeManga(it, manga) }
        }
    }

    private fun mangaRow(
        sourceId: String,
        id: String,
    ): ResultRow? = MangasTable.selectAll().where { (MangasTable.sourceId eq sourceId) and (MangasTable.externalId eq id) }.singleOrNull()

    private fun writeManga(
        statement: UpdateBuilder<*>,
        manga: Manga,
    ) {
        statement[MangasTable.sourceId] = manga.reference.sourceId
        statement[MangasTable.externalId] = manga.reference.id
        statement[MangasTable.referenceJson] = manga.reference.json
        statement[MangasTable.title] = manga.title
        statement[MangasTable.coverUrl] = manga.coverUrl
        statement[MangasTable.description] = manga.description
        statement[MangasTable.genresJson] = JsonValues.encode(manga.genres)
    }
}
