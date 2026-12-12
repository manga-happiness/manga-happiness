package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.repositories.CatalogRepository
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class ChapterCommentsPersistenceTest {
    @TempDir
    lateinit var temporary: Path

    private val source = "all.mangaplus"

    private fun reference(
        id: String,
        path: String,
    ) = SourceReference(source, id, """{"sourceId":"$source","id":"$id","url":"https://mangaplus.shueisha.co.jp/$path","metadata":{}}""")

    private fun chapter(
        id: String,
        commentsUrl: String? = null,
    ) = Chapter(reference(id, "viewer/$id"), "100", "Chapter $id", id, null, commentsUrl)

    @Test
    fun `comments links survive a reopen and chapters without one load without it`() {
        val path = temporary.resolve("business.sqlite")
        val catalog = PersistenceFixture(path).bean<CatalogRepository>()

        val manga = Manga(reference("100", "titles/100"), "Title")
        catalog.saveDetails(
            MangaDetails(
                manga,
                listOf(chapter("5011", "https://mangaplus.shueisha.co.jp/comments/5011"), chapter("5012")),
            ),
        )

        val reopened = PersistenceFixture(path).bean<CatalogRepository>()
        assertEquals("https://mangaplus.shueisha.co.jp/comments/5011", reopened.chapter(source, "100", "5011")!!.commentsUrl)
        assertNull(reopened.chapter(source, "100", "5012")!!.commentsUrl)
    }

    @Test
    fun `library snapshots keep the link and older snapshots read without it`() {
        val manga = Manga(reference("100", "titles/100"), "Title")
        val details =
            MangaDetails(
                manga,
                listOf(chapter("5011", "https://mangaplus.shueisha.co.jp/comments/5011"), chapter("5012")),
                "1.0.0",
            )

        val decoded = CatalogJson.details(CatalogJson.encodeDetails(details))
        assertEquals(details.chapters.map { it.commentsUrl }, decoded.chapters.map { it.commentsUrl })
        assertEquals(details.chapters[0].commentsUrl, CatalogJson.chapter(CatalogJson.encodeChapter(details.chapters[0])).commentsUrl)

        val older = CatalogJson.encodeChapter(chapter("5013")).replace(""","commentsUrl":null""", "")
        assertEquals(false, older.contains("commentsUrl"))
        assertNull(CatalogJson.chapter(older).commentsUrl)

        val unsafe = CatalogJson.encodeChapter(chapter("5014", "https://user:pw@example.test/c"))
        assertNull(CatalogJson.chapter(unsafe).commentsUrl)
    }
}
