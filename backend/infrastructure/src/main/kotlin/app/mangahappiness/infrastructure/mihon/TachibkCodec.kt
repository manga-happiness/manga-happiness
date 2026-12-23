// SPDX-License-Identifier: Apache-2.0
// Field numbers of the Mihon backup format (Backup, BackupManga, BackupChapter, BackupCategory,
// BackupTracking, BackupHistory, BackupSource, BackupPreference and Komikku's
// BackupMergedMangaReference) taken from the Apache-2.0
// backup models of Mihon (https://github.com/mihonapp/mihon) and Komikku
// (https://github.com/komikku-app/komikku, local reference 617c8788d5, notices pinned at
// 290267dd4c99f5b46812240fb0e4bc6b3ee8c562); Copyright the Mihon and Komikku contributors.
// Changes: an independent Kotlin wire-format reader/writer covering only the fields this
// application uses, counting variant fields without an equivalent and never reading credentials
// other than the private tracker tokens.
package app.mangahappiness.infrastructure.mihon

import app.mangahappiness.application.MihonBackupCodec
import app.mangahappiness.application.MihonFailure
import app.mangahappiness.application.models.MihonBackup
import app.mangahappiness.application.models.MihonCategory
import app.mangahappiness.application.models.MihonChapter
import app.mangahappiness.application.models.MihonHistory
import app.mangahappiness.application.models.MihonSource
import app.mangahappiness.application.models.MihonTrackerTokens
import app.mangahappiness.application.models.MihonTracking
import app.mangahappiness.application.models.MihonWork
import app.mangahappiness.application.models.MihonWorkIdentity
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.infrastructure.mihon.ProtoReader.Companion.WIRE_FIXED32
import app.mangahappiness.infrastructure.mihon.ProtoReader.Companion.WIRE_LENGTH
import app.mangahappiness.infrastructure.mihon.ProtoReader.Companion.WIRE_VARINT
import app.mangahappiness.infrastructure.mihon.ProtoReader.Companion.invalid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipException

/** Mihon `.tachibk` codec: gzip or raw protobuf in, gzip protobuf out. */
class TachibkCodec(
    private val maxWorks: Int = 100_000,
    private val maxChaptersPerWork: Int = 50_000,
) : MihonBackupCodec {
    override fun read(
        input: InputStream,
        maxBytes: Long,
    ): MihonBackup {
        val (bytes, compressed) = decompress(input, maxBytes)

        // An empty gzip stream is a backup without data; an empty file is not a backup.
        if (bytes.isEmpty() && !compressed) invalid()

        return try {
            Decoder(maxWorks, maxChaptersPerWork).backup(ProtoReader(bytes))
        } catch (failure: MihonFailure) {
            // A JSON text never parses as this protobuf ('{' and '[' open groups, which are refused).
            if (failure.code == MihonFailure.INVALID_FILE && looksLikeJson(bytes)) throw MihonFailure(MihonFailure.LEGACY_JSON)

            throw failure
        }
    }

    override fun write(
        backup: MihonBackup,
        output: OutputStream,
    ) {
        val writer = ProtoWriter()

        backup.works.forEach { work -> writer.message(1) { work(work) } }
        backup.categories.forEach { category ->
            writer.message(2) {
                string(1, category.name)
                long(2, category.order)
            }
        }
        backup.sources.forEach { source ->
            writer.message(101) {
                string(1, source.name)
                long(2, source.sourceId)
            }
        }
        GZIPOutputStream(output).use { it.write(writer.bytes()) }
    }

    private fun ProtoWriter.work(work: MihonWork) {
        long(1, work.source)
        string(2, work.url)
        string(3, work.title)
        work.artist?.let { string(4, it) }
        work.author?.let { string(5, it) }
        work.description?.let { string(6, it) }
        work.genres.forEach { string(7, it) }
        int(8, work.status)
        work.thumbnailUrl?.let { string(9, it) }
        long(13, work.dateAdded)
        work.chapters.forEach { chapter ->
            message(16) {
                string(1, chapter.url)
                string(2, chapter.name)
                chapter.scanlator?.let { string(3, it) }
                bool(4, chapter.read)
                long(6, chapter.lastPageRead)
                long(7, chapter.dateFetch)
                long(8, chapter.dateUpload)
                float(9, chapter.chapterNumber)
                long(10, chapter.sourceOrder)
            }
        }
        work.categories.forEach { long(17, it) }
        work.tracking.forEach { track ->
            message(18) {
                int(1, track.syncId)
                long(2, track.libraryId)
                string(4, track.trackingUrl)
                string(5, track.title)
                float(6, track.lastChapterRead)
                long(100, track.mediaId)
            }
        }
        bool(100, work.favorite)
        work.history.forEach { history ->
            message(104) {
                string(1, history.url)
                long(2, history.lastRead)
            }
        }
        work.alternativeTitles.forEach { string(114, it) }
        work.mergedWorks.forEach { member ->
            message(600) {
                bool(1, false)
                bool(2, true)
                int(3, 0)
                int(4, 0)
                bool(5, false)
                string(6, work.url)
                string(7, member.url)
                long(8, member.source)
            }
        }
        work.customTitle?.let { string(800, it) }
        work.customDescription?.let { string(804, it) }
    }

    private fun looksLikeJson(bytes: ByteArray): Boolean {
        var index = if (bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()) 3 else 0

        while (index < bytes.size && bytes[index].toInt().toChar() in " \t\r\n") index++

        return index < bytes.size && (bytes[index] == '{'.code.toByte() || bytes[index] == '['.code.toByte())
    }

    private fun decompress(
        input: InputStream,
        maxBytes: Long,
    ): Pair<ByteArray, Boolean> {
        val buffered = BufferedInputStream(input)

        buffered.mark(2)
        val magic = byteArrayOf(buffered.read().toByte(), buffered.read().toByte())

        buffered.reset()
        val compressed = magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
        val source =
            if (compressed) {
                try {
                    GZIPInputStream(buffered)
                } catch (_: ZipException) {
                    invalid()
                }
            } else {
                buffered
            }
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        var total = 0L

        try {
            source.use {
                while (true) {
                    val read = it.read(chunk)

                    if (read < 0) break
                    total += read
                    if (total > maxBytes) throw MihonFailure(MihonFailure.FILE_TOO_LARGE)
                    output.write(chunk, 0, read)
                }
            }
        } catch (_: ZipException) {
            invalid()
        } catch (_: java.io.EOFException) {
            invalid()
        }

        return output.toByteArray() to compressed
    }

    private class Decoder(
        private val maxWorks: Int,
        private val maxChapters: Int,
    ) {
        private val ignored = mutableMapOf<String, Int>()
        private val tokens = mutableMapOf<Int, TrackerCredentials>()

        private fun count(
            kind: String,
            amount: Int = 1,
        ) {
            if (amount > 0) ignored[kind] = (ignored[kind] ?: 0) + amount
        }

        fun backup(reader: ProtoReader): MihonBackup {
            val works = mutableListOf<MihonWork>()
            val categories = mutableListOf<MihonCategory>()
            val sources = mutableListOf<MihonSource>()

            while (reader.hasMore()) {
                val (number, wire) = reader.tag()

                when (number) {
                    1 -> {
                        if (works.size >= maxWorks) throw MihonFailure(MihonFailure.FILE_TOO_LARGE)
                        works += work(expect(reader, wire, WIRE_LENGTH).message())
                    }

                    2 -> {
                        categories += category(expect(reader, wire, WIRE_LENGTH).message())
                    }

                    101 -> {
                        sources += source(expect(reader, wire, WIRE_LENGTH).message())
                    }

                    104 -> {
                        preference(expect(reader, wire, WIRE_LENGTH).message())
                    }

                    105 -> {
                        count(MihonBackup.SOURCE_PREFERENCES).also { reader.skip(wire) }
                    }

                    106 -> {
                        count(MihonBackup.EXTENSION_REPOSITORIES).also { reader.skip(wire) }
                    }

                    600 -> {
                        count(MihonBackup.SAVED_SEARCHES).also { reader.skip(wire) }
                    }

                    610 -> {
                        count(MihonBackup.FEEDS).also { reader.skip(wire) }
                    }

                    else -> {
                        reader.skip(wire)
                    }
                }
            }

            return MihonBackup(works, categories, sources, MihonTrackerTokens(tokens.toMap()), ignored.toMap())
        }

        private fun work(reader: ProtoReader): MihonWork {
            var source: Long? = null
            var url: String? = null
            var title = ""
            var author: String? = null
            var artist: String? = null
            var description: String? = null
            val genres = mutableListOf<String>()
            var status = 0
            var thumbnail: String? = null
            var dateAdded = 0L
            var favorite = true
            val chapters = mutableListOf<MihonChapter>()
            val categories = mutableListOf<Long>()
            val tracking = mutableListOf<MihonTracking>()
            val history = mutableListOf<MihonHistory>()
            val mergedWorks = mutableListOf<MihonWorkIdentity>()
            val alternativeTitles = mutableListOf<String>()
            var customTitle: String? = null
            var customDescription: String? = null
            var customized = false

            while (reader.hasMore()) {
                val (number, wire) = reader.tag()

                when (number) {
                    1 -> {
                        source = expect(reader, wire, WIRE_VARINT).varint()
                    }

                    2 -> {
                        url = expect(reader, wire, WIRE_LENGTH).string()
                    }

                    3 -> {
                        title = expect(reader, wire, WIRE_LENGTH).string()
                    }

                    4 -> {
                        artist = expect(reader, wire, WIRE_LENGTH).string()
                    }

                    5 -> {
                        author = expect(reader, wire, WIRE_LENGTH).string()
                    }

                    6 -> {
                        description = expect(reader, wire, WIRE_LENGTH).string()
                    }

                    7 -> {
                        genres += expect(reader, wire, WIRE_LENGTH).string()
                    }

                    8 -> {
                        status = expect(reader, wire, WIRE_VARINT).varint().toInt()
                    }

                    9 -> {
                        thumbnail = expect(reader, wire, WIRE_LENGTH).string()
                    }

                    13 -> {
                        dateAdded = expect(reader, wire, WIRE_VARINT).varint()
                    }

                    16 -> {
                        if (chapters.size >= maxChapters) throw MihonFailure(MihonFailure.FILE_TOO_LARGE)
                        chapters += chapter(expect(reader, wire, WIRE_LENGTH).message())
                    }

                    17 -> {
                        longs(reader, wire, categories)
                    }

                    18 -> {
                        tracking(expect(reader, wire, WIRE_LENGTH).message())?.let { tracking += it }
                    }

                    100 -> {
                        favorite = expect(reader, wire, WIRE_VARINT).varint() != 0L
                    }

                    104 -> {
                        history += history(expect(reader, wire, WIRE_LENGTH).message())
                    }

                    110 -> {
                        if (expect(reader, wire, WIRE_LENGTH).string().isNotBlank()) count(MihonBackup.NOTES)
                    }

                    114 -> {
                        val name = expect(reader, wire, WIRE_LENGTH).string()
                        if (name.isNotBlank() && alternativeTitles.size < MAX_NAMES) alternativeTitles += name
                    }

                    600 -> {
                        mergedWork(expect(reader, wire, WIRE_LENGTH).message())?.let(mergedWorks::add)
                    }

                    602 -> {
                        if (expect(reader, wire, WIRE_VARINT).varint() != 0L) customized = true
                    }

                    800 -> {
                        customTitle = expect(reader, wire, WIRE_LENGTH).string().takeIf(String::isNotBlank)
                    }

                    804 -> {
                        customDescription = expect(reader, wire, WIRE_LENGTH).string()
                    }

                    603, 801, 802, 805 -> {
                        reader.skip(wire)
                        customized = true
                    }

                    else -> {
                        reader.skip(wire)
                    }
                }
            }

            if (customized) count(MihonBackup.CUSTOM_METADATA)
            count(MihonBackup.BOOKMARKS, chapters.count { it.bookmark })

            return MihonWork(
                source = source ?: invalid(),
                url = url?.takeIf { it.isNotEmpty() } ?: invalid(),
                title = title,
                author = author,
                artist = artist,
                description = description,
                genres = genres,
                status = status,
                thumbnailUrl = thumbnail,
                dateAdded = dateAdded,
                favorite = favorite,
                chapters = chapters,
                categories = categories,
                tracking = tracking,
                history = history,
                mergedWorks = mergedWorks,
                customTitle = customTitle,
                customDescription = customDescription,
                alternativeTitles = alternativeTitles,
            )
        }

        private fun mergedWork(reader: ProtoReader): MihonWorkIdentity? {
            var url: String? = null
            var source: Long? = null
            while (reader.hasMore()) {
                val (field, wire) = reader.tag()
                when (field) {
                    7 -> url = expect(reader, wire, WIRE_LENGTH).string()
                    8 -> source = expect(reader, wire, WIRE_VARINT).varint()
                    else -> reader.skip(wire)
                }
            }
            return MihonWorkIdentity(source ?: return null, url?.takeIf { it.isNotBlank() } ?: return null)
        }

        private fun chapter(reader: ProtoReader): MihonChapter {
            var url: String? = null
            var name = ""
            var scanlator: String? = null
            var read = false
            var bookmark = false
            var lastPage = 0L
            var fetched = 0L
            var uploaded = 0L
            var number = -1f
            var order = 0L

            while (reader.hasMore()) {
                val (field, wire) = reader.tag()

                when (field) {
                    1 -> url = expect(reader, wire, WIRE_LENGTH).string()
                    2 -> name = expect(reader, wire, WIRE_LENGTH).string()
                    3 -> scanlator = expect(reader, wire, WIRE_LENGTH).string()
                    4 -> read = expect(reader, wire, WIRE_VARINT).varint() != 0L
                    5 -> bookmark = expect(reader, wire, WIRE_VARINT).varint() != 0L
                    6 -> lastPage = expect(reader, wire, WIRE_VARINT).varint()
                    7 -> fetched = expect(reader, wire, WIRE_VARINT).varint()
                    8 -> uploaded = expect(reader, wire, WIRE_VARINT).varint()
                    9 -> number = Float.fromBits(expect(reader, wire, WIRE_FIXED32).fixed32())
                    10 -> order = expect(reader, wire, WIRE_VARINT).varint()
                    else -> reader.skip(wire)
                }
            }

            return MihonChapter(
                url = url?.takeIf { it.isNotEmpty() } ?: invalid(),
                name = name,
                scanlator = scanlator,
                read = read,
                bookmark = bookmark,
                lastPageRead = lastPage.coerceAtLeast(0),
                dateFetch = fetched,
                dateUpload = uploaded,
                chapterNumber = number,
                sourceOrder = order,
            )
        }

        private fun category(reader: ProtoReader): MihonCategory {
            var name: String? = null
            var order = 0L

            while (reader.hasMore()) {
                val (field, wire) = reader.tag()

                when (field) {
                    1 -> name = expect(reader, wire, WIRE_LENGTH).string()
                    2 -> order = expect(reader, wire, WIRE_VARINT).varint()
                    else -> reader.skip(wire)
                }
            }

            return MihonCategory(name ?: invalid(), order)
        }

        private fun tracking(reader: ProtoReader): MihonTracking? {
            var syncId: Int? = null
            var libraryId = 0L
            var legacyMedia = 0L
            var media = 0L
            var url = ""
            var title = ""
            var lastChapter = 0f
            var status = false

            while (reader.hasMore()) {
                val (field, wire) = reader.tag()

                when (field) {
                    1 -> syncId = expect(reader, wire, WIRE_VARINT).varint().toInt()
                    2 -> libraryId = expect(reader, wire, WIRE_VARINT).varint()
                    3 -> legacyMedia = expect(reader, wire, WIRE_VARINT).varint()
                    4 -> url = expect(reader, wire, WIRE_LENGTH).string()
                    5 -> title = expect(reader, wire, WIRE_LENGTH).string()
                    6 -> lastChapter = Float.fromBits(expect(reader, wire, WIRE_FIXED32).fixed32())
                    8 -> if (Float.fromBits(expect(reader, wire, WIRE_FIXED32).fixed32()) != 0f) status = true
                    9 -> if (expect(reader, wire, WIRE_VARINT).varint() != 0L) status = true
                    100 -> media = expect(reader, wire, WIRE_VARINT).varint()
                    else -> reader.skip(wire)
                }
            }
            if (status) count(MihonBackup.TRACKER_STATUS)
            val id = syncId ?: invalid()
            val remote = media.takeIf { it != 0L } ?: legacyMedia

            if (id !in SUPPORTED_TRACKERS || remote <= 0L) {
                count(MihonBackup.UNSUPPORTED_TRACKERS)

                return null
            }

            return MihonTracking(id, remote, libraryId, url, title, lastChapter)
        }

        private fun history(reader: ProtoReader): MihonHistory {
            var url: String? = null
            var lastRead = 0L

            while (reader.hasMore()) {
                val (field, wire) = reader.tag()

                when (field) {
                    1 -> url = expect(reader, wire, WIRE_LENGTH).string()
                    2 -> lastRead = expect(reader, wire, WIRE_VARINT).varint()
                    3 -> if (expect(reader, wire, WIRE_VARINT).varint() != 0L) count(MihonBackup.READ_DURATION)
                    else -> reader.skip(wire)
                }
            }

            return MihonHistory(url ?: invalid(), lastRead)
        }

        private fun source(reader: ProtoReader): MihonSource {
            var name = ""
            var id: Long? = null

            while (reader.hasMore()) {
                val (field, wire) = reader.tag()

                when (field) {
                    1 -> name = expect(reader, wire, WIRE_LENGTH).string()
                    2 -> id = expect(reader, wire, WIRE_VARINT).varint()
                    else -> reader.skip(wire)
                }
            }

            return MihonSource(id ?: invalid(), name)
        }

        /** Keeps only the private tracker tokens (string values); every other preference is counted. */
        private fun preference(reader: ProtoReader) {
            var key: String? = null
            var value: ProtoReader? = null

            while (reader.hasMore()) {
                val (field, wire) = reader.tag()

                when (field) {
                    1 -> key = expect(reader, wire, WIRE_LENGTH).string()
                    2 -> value = expect(reader, wire, WIRE_LENGTH).message()
                    else -> reader.skip(wire)
                }
            }
            val syncId =
                key
                    ?.let { TOKEN_KEY.matchEntire(it) }
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull()
            val token = value?.let(::stringValue)

            val credentials = if (syncId != null && syncId in SUPPORTED_TRACKERS) token?.let(::credentials) else null
            if (syncId != null && credentials != null) {
                tokens[syncId] = credentials
            } else {
                count(MihonBackup.APP_PREFERENCES)
            }
        }

        /** A polymorphic `PreferenceValue`: (1) serial name, (2) the value message with its field 1. */
        private fun stringValue(reader: ProtoReader): String? {
            var type: String? = null
            var content: ProtoReader? = null

            while (reader.hasMore()) {
                val (field, wire) = reader.tag()

                when {
                    field == 1 && wire == WIRE_LENGTH -> type = reader.string()
                    field == 2 && wire == WIRE_LENGTH -> content = reader.message()
                    else -> reader.skip(wire)
                }
            }
            if (type?.endsWith("StringPreferenceValue") != true || content == null) return null
            var text: String? = null

            while (content.hasMore()) {
                val (field, wire) = content.tag()

                if (field == 1 && wire == WIRE_LENGTH) text = content.string() else content.skip(wire)
            }

            return text
        }

        /**
         * The OAuth token JSON Mihon keeps per tracker: `access_token`, an optional `refresh_token`
         * and the expiry as AniList's `expires` (epoch ms) or `created_at` + `expires_in` (seconds).
         * Anything else is not a usable credential.
         */
        private fun credentials(text: String): TrackerCredentials? {
            val value = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null

            fun field(name: String) = (value[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }
            val access = field("access_token")?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: return null
            val refresh = field("refresh_token")?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            val expires =
                field("expires")?.longOrNull
                    ?: field("created_at")?.longOrNull?.let { created -> field("expires_in")?.longOrNull?.let { (created + it) * 1000 } }
            return TrackerCredentials(access, refresh, expires)
        }

        private fun longs(
            reader: ProtoReader,
            wire: Int,
            into: MutableList<Long>,
        ) {
            when (wire) {
                WIRE_VARINT -> {
                    into += reader.varint()
                }

                WIRE_LENGTH -> {
                    val packed = reader.message()

                    while (packed.hasMore()) into += packed.varint()
                }

                else -> {
                    invalid()
                }
            }
        }

        private fun expect(
            reader: ProtoReader,
            wire: Int,
            expected: Int,
        ): ProtoReader = if (wire == expected) reader else invalid()
    }

    private companion object {
        val SUPPORTED_TRACKERS = setOf(1, 2, 3)

        /** Alternative names read per work; the import keeps fewer. */
        const val MAX_NAMES = 1_000
        val TOKEN_KEY = Regex("""__PRIVATE_track_token_(\d+)""")
    }
}
