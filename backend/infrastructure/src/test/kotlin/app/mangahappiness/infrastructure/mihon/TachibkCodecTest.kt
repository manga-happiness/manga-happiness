package app.mangahappiness.infrastructure.mihon

import app.mangahappiness.application.MihonFailure
import app.mangahappiness.application.models.MihonBackup
import app.mangahappiness.application.models.MihonCategory
import app.mangahappiness.application.models.MihonChapter
import app.mangahappiness.application.models.MihonHistory
import app.mangahappiness.application.models.MihonSource
import app.mangahappiness.application.models.MihonTracking
import app.mangahappiness.application.models.MihonWork
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class TachibkCodecTest {
    private val codec = TachibkCodec()

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                GZIPOutputStream(out).use {
                    it.write(bytes)
                }
            }.toByteArray()

    private fun read(
        bytes: ByteArray,
        max: Long = 1_000_000,
    ) = codec.read(ByteArrayInputStream(bytes), max)

    private fun ProtoWriter.stringPreference(
        key: String,
        value: String,
        type: String = "eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue",
    ) = message(104) {
        string(1, key)
        message(2) {
            string(1, type)
            message(2) { string(1, value) }
        }
    }

    private fun ProtoWriter.chapter(
        url: String,
        read: Boolean,
        page: Long,
        number: Float,
        bookmark: Boolean = false,
    ) = message(16) {
        string(1, url)
        string(2, "Capítulo $number")
        bool(4, read)
        bool(5, bookmark)
        long(6, page)
        float(9, number)
        long(10, 3)
        long(11, 1_700_000_000_000) // lastModifiedAt (Mihon)
        long(12, 7) // version (Mihon)
    }

    /** Mihon 0.17+: versions, extension repositories and private tracker tokens. */
    private fun mihon(): ByteArray =
        ProtoWriter()
            .apply {
                message(1) {
                    long(1, 6813136769153267900)
                    string(2, "/br/manga/65a1b2")
                    string(3, "Obra")
                    string(7, "Ação")
                    string(7, "Drama")
                    chapter("/br/manga/c1", read = true, page = 0, number = 1f)
                    chapter("/br/manga/c2", read = false, page = 11, number = 2.5f)
                    long(17, 0)
                    message(18) {
                        int(1, 2)
                        long(2, 0)
                        string(4, "https://anilist.co/manga/30013")
                        float(8, 7f)
                        int(9, 1)
                        long(100, 30013)
                    }
                    bool(100, true)
                    message(104) {
                        string(1, "/br/manga/c2")
                        long(2, 1_700_000_000_000)
                        long(3, 60_000)
                    }
                    long(109, 4)
                    string(110, "")
                }
                message(2) {
                    string(1, "Lendo")
                    long(2, 0)
                    long(100, 0)
                }
                message(101) {
                    string(1, "MangaFlix")
                    long(2, 6813136769153267900)
                }
                stringPreference("__PRIVATE_track_token_2", """{"access_token":"secret-token","expires":1}""")
                stringPreference("pref_theme", "dark")
                message(106) { string(1, "https://example.test/repo") }
            }.bytes()

    /** TachiyomiSY: saved searches, merged references, flat metadata, custom metadata and the legacy tracker media field. */
    private fun tachiyomiSy(): ByteArray =
        ProtoWriter()
            .apply {
                message(1) {
                    long(1, 2834885536325274328)
                    string(2, "a-espada")
                    string(3, "A Espada")
                    chapter("/a-espada/1", read = true, page = 0, number = 1f)
                    message(18) {
                        int(1, 1)
                        long(3, 21) // legacy media id
                    }
                    message(18) {
                        int(1, 9) // an unsupported tracker
                        long(100, 5)
                    }
                    message(600) { string(1, "merged") }
                    message(601) { long(1, 1) }
                    int(602, 2)
                    string(800, "Custom title")
                    string(804, "Custom description")
                }
                message(600) { string(1, "saved search") }
            }.bytes()

    /** Komikku: feeds, notes, bookmarks and packed category references. */
    private fun komikku(): ByteArray =
        ProtoWriter()
            .apply {
                message(1) {
                    long(1, 2834885536325274328)
                    string(2, "outra")
                    string(3, "Outra")
                    chapter("/outra/10", read = false, page = 4, number = 10f, bookmark = true)
                    bytes(17, byteArrayOf(0, 1)) // packed repeated category orders 0 and 1
                    string(110, "minha nota")
                    string(805, "Custom genre")
                }
                message(610) { string(1, "feed") }
                message(105) { string(1, "source prefs") }
            }.bytes()

    @Test
    fun `reads a gzip Mihon backup with sources, categories, progress, links and tokens`() {
        val backup = read(gzip(mihon()))
        val work = backup.works.single()

        assertEquals(6813136769153267900, work.source)
        assertEquals("/br/manga/65a1b2", work.url)
        assertEquals(listOf("Ação", "Drama"), work.genres)
        assertEquals(listOf(true, false), work.chapters.map { it.read })
        assertEquals(11, work.chapters[1].lastPageRead)
        assertEquals(2.5f, work.chapters[1].chapterNumber)
        assertEquals(listOf(0L), work.categories)
        assertEquals(listOf(MihonTracking(2, 30013, 0, "https://anilist.co/manga/30013", "", 0f)), work.tracking)
        assertEquals(listOf(MihonHistory("/br/manga/c2", 1_700_000_000_000)), work.history)
        assertEquals(listOf(MihonCategory("Lendo", 0)), backup.categories)
        assertEquals(listOf(MihonSource(6813136769153267900, "MangaFlix")), backup.sources)
        assertEquals(setOf(2), backup.trackerTokens.bySyncId.keys)
        assertEquals(
            "secret-token",
            backup.trackerTokens.bySyncId
                .getValue(2)
                .accessToken,
        )
        assertEquals(
            1L,
            backup.trackerTokens.bySyncId
                .getValue(2)
                .expiresAt,
        )
        assertFalse(backup.trackerTokens.toString().contains("secret-token"))
        assertEquals(1, backup.ignored[MihonBackup.APP_PREFERENCES])
        assertEquals(1, backup.ignored[MihonBackup.EXTENSION_REPOSITORIES])
        assertEquals(1, backup.ignored[MihonBackup.READ_DURATION])
        assertEquals(1, backup.ignored[MihonBackup.TRACKER_STATUS])
        assertEquals(null, backup.ignored[MihonBackup.NOTES])
    }

    @Test
    fun `reads an uncompressed TachiyomiSY backup, ignoring its variant fields`() {
        val backup = read(tachiyomiSy())
        val work = backup.works.single()

        assertEquals(listOf(MihonTracking(1, 21)), work.tracking)
        assertEquals("A Espada", work.title)
        assertEquals("Custom title", work.customTitle)
        assertEquals("Custom description", work.customDescription)
        assertEquals(1, backup.ignored[MihonBackup.SAVED_SEARCHES])
        // Only the customized status has no equivalent.
        assertEquals(1, backup.ignored[MihonBackup.CUSTOM_METADATA])
        assertEquals(1, backup.ignored[MihonBackup.UNSUPPORTED_TRACKERS])
        assertTrue(backup.trackerTokens.bySyncId.isEmpty())
    }

    @Test
    fun `reads a Komikku backup and counts notes, bookmarks and feeds`() {
        val backup = read(gzip(komikku()))
        val chapter =
            backup.works
                .single()
                .chapters
                .single()

        assertTrue(chapter.bookmark)
        assertEquals(listOf(0L, 1L), backup.works.single().categories)
        assertEquals(4, chapter.lastPageRead)
        assertEquals(1, backup.ignored[MihonBackup.NOTES])
        assertEquals(1, backup.ignored[MihonBackup.BOOKMARKS])
        assertEquals(1, backup.ignored[MihonBackup.FEEDS])
        assertEquals(1, backup.ignored[MihonBackup.SOURCE_PREFERENCES])
        assertEquals(1, backup.ignored[MihonBackup.CUSTOM_METADATA])
    }

    @Test
    fun `carries customized names and alternative titles without changing the common fields`() {
        val plain = MihonWork(source = 1, url = "/a", title = "Shown", description = "Text", chapters = listOf(MihonChapter("/a/1", "1")))
        val edited = plain.copy(customTitle = "Shown", customDescription = "", alternativeTitles = listOf("Other", "Outro"))

        fun written(work: MihonWork) =
            ByteArrayOutputStream()
                .also { TachibkCodec().write(MihonBackup(listOf(work)), it) }
                .toByteArray()
        assertEquals(edited, read(written(edited)).works.single())
        assertEquals(plain, read(written(plain)).works.single())
        assertEquals(null, read(written(edited)).ignored[MihonBackup.CUSTOM_METADATA])
        // A blank name is no name, and one without the fields keeps none.
        assertEquals(null, read(written(plain.copy(customTitle = " "))).works.single().customTitle)
        assertEquals(emptyList<String>(), read(written(plain)).works.single().alternativeTitles)
    }

    @Test
    fun `refuses legacy JSON backups, plain or gzip, and other files`() {
        val json = """  {"version":2,"mangas":[]}""".toByteArray()

        assertEquals(MihonFailure.LEGACY_JSON, assertThrows<MihonFailure> { read(json) }.code)
        assertEquals(MihonFailure.LEGACY_JSON, assertThrows<MihonFailure> { read(gzip(json)) }.code)
        assertEquals(MihonFailure.INVALID_FILE, assertThrows<MihonFailure> { read("PK\u0003\u0004 not a backup".toByteArray()) }.code)
        assertEquals(MihonFailure.INVALID_FILE, assertThrows<MihonFailure> { read(ByteArray(0)) }.code)
        assertTrue(read(gzip(ByteArray(0))).works.isEmpty())
        assertEquals(MihonFailure.INVALID_FILE, assertThrows<MihonFailure> { read(mihon().copyOf(40)) }.code)
        assertEquals(MihonFailure.INVALID_FILE, assertThrows<MihonFailure> { read(byteArrayOf(0x1f, 0x8b.toByte(), 1, 2, 3)) }.code)
    }

    @Test
    fun `bounds the decompressed size`() {
        assertEquals(MihonFailure.FILE_TOO_LARGE, assertThrows<MihonFailure> { read(gzip(ByteArray(10_000) { 0x08 }), max = 1_000) }.code)
    }

    @Test
    fun `writes a gzip backup that reads back without credentials`() {
        val written =
            MihonBackup(
                works =
                    listOf(
                        MihonWork(
                            source = 6813136769153267900,
                            url = "/br/manga/65a1b2",
                            title = "Obra",
                            genres = listOf("Ação"),
                            chapters = listOf(MihonChapter("/br/manga/c1", "Capítulo 1", read = true, chapterNumber = 1f, sourceOrder = 1)),
                            categories = listOf(1),
                            tracking = listOf(MihonTracking(1, 21, trackingUrl = "https://myanimelist.net/manga/21")),
                            history = listOf(MihonHistory("/br/manga/c1", 5)),
                        ),
                    ),
                categories = listOf(MihonCategory("Lendo", 1)),
                sources = listOf(MihonSource(6813136769153267900, "MangaFlix")),
            )
        val bytes = ByteArrayOutputStream().also { codec.write(written, it) }.toByteArray()

        assertEquals(0x1f.toByte(), bytes[0])
        val back = read(bytes)

        assertEquals(written.works, back.works)
        assertEquals(written.categories, back.categories)
        assertEquals(written.sources, back.sources)
        assertTrue(back.trackerTokens.bySyncId.isEmpty())
    }
}
