package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadedChapter
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The chapter identity a final output manifest (version 1) records in its optional `chapter` object:
 * source, work, chapter and canonical number, with the same textual IDs as the contracts and no
 * paths, origin URLs or credentials, plus the platform chapter `key` of a chapter of a library work.
 * A chapter that gained its key after the download has a `chapter` without `key`.
 */
internal object ManifestIdentity {
    const val FIELD = "chapter"

    private const val MAX_ID_LENGTH = 512

    data class Identity(
        val sourceId: String,
        val mangaId: String,
        val chapterId: String,
        val number: String?,
        val key: String? = null,
    )

    /** The identity of [job], the one its output records. */
    fun of(job: DownloadJob): Identity = Identity(job.sourceId, job.mangaId, job.chapterId, job.chapterNumber, job.chapterKey)

    /** The identity of [chapter], the one its output must record. */
    fun of(chapter: DownloadedChapter): Identity =
        Identity(chapter.sourceId, chapter.mangaId, chapter.chapterId, chapter.chapterNumber, chapter.chapterKey)

    /** The `chapter` object of [identity] as JSON; `key` only for a chapter with a key. */
    fun element(identity: Identity): JsonObject =
        JsonObject(
            linkedMapOf(
                "sourceId" to identity.sourceId,
                "mangaId" to identity.mangaId,
                "chapterId" to identity.chapterId,
                "number" to identity.number,
            ).apply { identity.key?.let { put("key", it) } }
                .mapValues { (_, value) -> JsonPrimitive(value) },
        )

    /** The well-formed identity of [manifest], or null when it is absent or malformed. */
    fun read(manifest: JsonElement): Identity? {
        val value = manifest.field(FIELD) as? JsonObject ?: return null
        val sourceId = text(value["sourceId"]) ?: return null
        val mangaId = text(value["mangaId"]) ?: return null
        val chapterId = text(value["chapterId"]) ?: return null
        val number = value["number"]
        val parsed =
            when {
                number == null || number is JsonNull -> null
                number is JsonPrimitive && number.isString && number.content.length in 1..MAX_ID_LENGTH -> number.content
                else -> return null
            }
        val key = value["key"]
        val parsedKey =
            when {
                key == null || key is JsonNull -> null
                else -> text(key) ?: return null
            }
        return Identity(sourceId, mangaId, chapterId, parsed, parsedKey)
    }

    /** Whether [manifest] has the `chapter` object at all. */
    fun present(manifest: JsonElement): Boolean = manifest.field(FIELD).let { it != null && it !is JsonNull }

    /**
     * Whether [manifest] agrees with [expected]: a manifest without `chapter` agrees, one with a
     * malformed identity or naming another source, work or chapter does not. The number and the key it
     * records are those the chapter had when the output was made: the source may correct the number,
     * and a migrated work gives the chapter the key of its number in the new list, so the record alone
     * says which they are now.
     */
    fun matches(
        manifest: JsonElement,
        expected: Identity,
    ): Boolean {
        if (!present(manifest)) return true
        val identity = read(manifest) ?: return false
        return identity.sourceId == expected.sourceId && identity.mangaId == expected.mangaId &&
            identity.chapterId == expected.chapterId
    }

    /** The downloaded chapter id a manifest names in `downloadId`; null when it names none. */
    fun downloadId(manifest: JsonElement): String? {
        val download = manifest.field(DOWNLOAD_ID)?.let { if (it.isText()) scalar(it) else return null }
        return download?.takeIf { it.isNotEmpty() }
    }

    const val DOWNLOAD_ID = "downloadId"

    private fun text(node: JsonElement?): String? =
        (node as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= MAX_ID_LENGTH }
}
