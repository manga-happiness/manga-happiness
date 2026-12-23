package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterCommentsBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Catalog snapshots as stored in business SQLite. Domain types are encoded explicitly with the field
 * names the stored rows already use; decoding tolerates missing optional fields (they are null).
 */
internal object CatalogJson {
    /** A plain value (maps, lists, strings, numbers, booleans, enums), such as a domain event payload. */
    fun encode(value: Any): String = JsonValues.encode(value)

    /** Details as stored, chapters without their derived canonical number. */
    fun encodeDetails(value: MangaDetails): String =
        JsonValues.print(
            JsonObject(
                linkedMapOf(
                    "manga" to mangaFields(value.manga),
                    "chapters" to JsonArray(value.chapters.map(::chapterFields)),
                    "sourceRevision" to JsonPrimitive(value.sourceRevision),
                ),
            ),
        )

    fun encodeChapter(value: Chapter): String = JsonValues.print(chapterFields(value))

    /** A work snapshot, as a job stores it; [manga] reads it back. */
    fun encodeManga(value: Manga): String = JsonValues.print(mangaFields(value))

    /**
     * A cached catalog value (a search page or a details snapshot) as JSON, whose size weighs the
     * entry in the transient catalog; any other value is encoded as a plain value.
     */
    fun encodeCached(value: Any): String =
        when (value) {
            is MangaPage -> {
                JsonValues.print(
                    JsonObject(
                        linkedMapOf(
                            "items" to JsonArray(value.items.map(::mangaFields)),
                            "page" to JsonPrimitive(value.page),
                            "hasNextPage" to JsonPrimitive(value.hasNextPage),
                        ),
                    ),
                )
            }

            is CatalogSnapshot -> {
                JsonValues.print(
                    JsonObject(
                        linkedMapOf(
                            "details" to JsonValues.parse(encodeDetails(value.details)),
                            "obtainedAt" to JsonPrimitive(value.obtainedAt),
                            "chaptersObtainedAt" to JsonPrimitive(value.chaptersObtainedAt),
                        ),
                    ),
                )
            }

            else -> {
                encode(value)
            }
        }

    fun chapter(value: String): Chapter = chapter(JsonValues.parse(value))

    private fun chapterFields(value: Chapter) =
        JsonObject(
            linkedMapOf(
                "reference" to referenceFields(value.reference),
                "mangaId" to JsonPrimitive(value.mangaId),
                "name" to JsonPrimitive(value.name),
                "number" to JsonPrimitive(value.number),
                "uploadedAt" to JsonPrimitive(value.uploadedAt),
                "commentsUrl" to JsonPrimitive(value.commentsUrl),
                "thumbnailUrl" to JsonPrimitive(value.thumbnailUrl),
            ),
        )

    private fun mangaFields(value: Manga) =
        JsonObject(
            linkedMapOf(
                "reference" to referenceFields(value.reference),
                "title" to JsonPrimitive(value.title),
                "coverUrl" to JsonPrimitive(value.coverUrl),
                "description" to JsonPrimitive(value.description),
                "genres" to JsonArray(value.genres.map { JsonPrimitive(it) }),
                "status" to JsonPrimitive(value.status),
                "completed" to JsonPrimitive(value.completed),
                "alternateTitles" to JsonArray(value.alternateTitles.map { JsonPrimitive(it) }),
            ),
        )

    private fun referenceFields(value: SourceReference) =
        JsonObject(
            linkedMapOf(
                "sourceId" to JsonPrimitive(value.sourceId),
                "id" to JsonPrimitive(value.id),
                "json" to JsonPrimitive(value.json),
                "url" to JsonPrimitive(value.url),
            ),
        )

    fun manga(value: String): Manga = manga(JsonValues.parse(value))

    fun details(value: String): MangaDetails {
        val node = JsonValues.parse(value)
        return MangaDetails(
            manga(node.field("manga")),
            node.field("chapters").elements().map(::chapter),
            text(node, "sourceRevision"),
        )
    }

    private fun chapter(node: JsonElement?): Chapter =
        Chapter(
            reference(node.field("reference")),
            scalar(node.field("mangaId")),
            scalar(node.field("name")),
            text(node, "number"),
            text(node, "uploadedAt"),
            ChapterCommentsBusinessService.publicUrl(text(node, "commentsUrl")),
            ChapterCommentsBusinessService.publicUrl(text(node, "thumbnailUrl")),
        )

    private fun manga(node: JsonElement?): Manga =
        Manga(
            reference(node.field("reference")),
            scalar(node.field("title")),
            text(node, "coverUrl"),
            text(node, "description"),
            node.field("genres").elements().map(::scalar),
            text(node, "status"),
            // Snapshots stored before these names were read have no such field.
            node.field("alternateTitles").elements().map(::scalar),
        )

    private fun reference(node: JsonElement?): SourceReference =
        SourceReference(scalar(node.field("sourceId")), scalar(node.field("id")), scalar(node.field("json")), text(node, "url"))

    private fun text(
        node: JsonElement?,
        key: String,
    ): String? = (node.field(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
