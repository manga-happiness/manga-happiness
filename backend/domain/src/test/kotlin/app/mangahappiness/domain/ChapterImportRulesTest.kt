package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.imports.AssignmentOrigin
import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.models.imports.ImportAssignment
import app.mangahappiness.domain.models.imports.ImportDetection
import app.mangahappiness.domain.models.imports.ImportItemKind
import app.mangahappiness.domain.models.imports.ImportSessionState
import app.mangahappiness.domain.models.imports.ImportSettings
import app.mangahappiness.domain.models.imports.ImportedChapterIdentity
import app.mangahappiness.domain.models.imports.LocalChapterDraft
import app.mangahappiness.domain.models.imports.SuggestionLayer
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.WorkMetadata
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterImportBusinessService
import app.mangahappiness.domain.services.ChapterImportBusinessService.Blocker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.ZoneOffset

class ChapterImportRulesTest {
    private fun chapter(
        id: String,
        number: String?,
        name: String = "Capítulo $number",
    ) = Chapter(SourceReference("source", id, """{"id":"$id"}"""), "manga", name, number)

    private fun entry(
        title: String,
        chapters: List<LibraryChapter>,
        libraryId: String = "lib-$title",
    ): LibraryEntry {
        val details = MangaDetails(Manga(SourceReference("source", "manga", "{}"), title), chapters.map { it.chapter })
        return LibraryEntry(MangaIdentity("source", "manga"), CatalogSnapshot(details, 1), 1, "rev-$title", libraryId, chapters = chapters)
    }

    private fun item(
        id: String,
        path: String,
        kind: ImportItemKind = ImportItemKind.ARCHIVE,
        detection: ImportDetection = ImportDetection(chapterName = ChapterImportBusinessService.itemName(path, kind)),
    ) = ChapterImportItem(id, "session", 0, path, kind, 1, 1, detection = detection, marked = true)

    @Test
    fun `natural order compares numbers by value`() {
        assertEquals(
            listOf("1.jpg", "2.jpg", "10.jpg"),
            listOf("10.jpg", "2.jpg", "1.jpg").sortedWith(ChapterImportBusinessService.naturalOrder),
        )
        assertEquals(
            listOf("a/page 2.png", "a/Page 10.png", "b/page 1.png"),
            listOf("b/page 1.png", "a/Page 10.png", "a/page 2.png").sortedWith(ChapterImportBusinessService.naturalOrder),
        )
        assertEquals(
            listOf("000001__000001.jpg", "000001__000002.jpg", "000002__000001.jpg"),
            listOf("000002__000001.jpg", "000001__000002.jpg", "000001__000001.jpg").sortedWith(ChapterImportBusinessService.naturalOrder),
        )
    }

    @Test
    fun `titles match without case, accents or punctuation`() {
        assertEquals(
            ChapterImportBusinessService.normalizedTitle("Solo Leveling"),
            ChapterImportBusinessService.normalizedTitle("  SOLO-leveling! "),
        )
        assertEquals(ChapterImportBusinessService.normalizedTitle("Ação"), ChapterImportBusinessService.normalizedTitle("acao"))
    }

    @Test
    fun `the Mihon layout gives the work title and the chapter without the scanlator`() {
        assertEquals(
            "Solo Leveling" to "Capítulo 10",
            ChapterImportBusinessService.mihonLayout("Toon Livre (PT-BR)/Solo Leveling/Equipe_Capítulo 10", ImportItemKind.FOLDER),
        )
        assertEquals(
            "Solo Leveling" to "Chapter 3",
            ChapterImportBusinessService.mihonLayout("downloads/MangaDex (EN)/Solo Leveling/Chapter 3.cbz", ImportItemKind.ARCHIVE),
        )
        assertNull(ChapterImportBusinessService.mihonLayout("Solo Leveling/Chapter 3.cbz", ImportItemKind.ARCHIVE))
        assertNull(ChapterImportBusinessService.mihonLayout("Uploads/Solo Leveling/Chapter 3", ImportItemKind.FOLDER))
    }

    @Test
    fun `numbers come from the manifest, then ComicInfo, then the name without the work title`() {
        val manifest = ImportDetection(ImportedChapterIdentity("s", "m", "c", "7.5"), comicNumber = "8", chapterName = "Cap 9")
        assertEquals("7.5", ChapterImportBusinessService.number(item("a", "a.cbz", detection = manifest), null)?.text)
        assertEquals("8", ChapterImportBusinessService.number(item("b", "b.cbz", detection = manifest.copy(identity = null)), null)?.text)
        val named = item("c", "Kingdom 3 - Cap. 45.cbz")
        assertEquals("45", ChapterImportBusinessService.number(named, "Kingdom 3")?.text)
        assertNull(ChapterImportBusinessService.number(item("d", "extras.cbz"), null))
        assertNull(ChapterImportBusinessService.layer(item("d", "extras.cbz")))
        assertEquals(SuggestionLayer.NAME, ChapterImportBusinessService.layer(named))
    }

    @Test
    fun `a chosen work matches the chapter by number, keeps a picked chapter and suggestions never assign`() {
        val list = listOf(LibraryChapter(chapter("c45", "45"), 1, 1), LibraryChapter(chapter("c46", "46"), 1, 1))
        val work = entry("Kingdom", list)
        val named = item("a", "Cap. 45.cbz")
        val suggestion =
            ChapterImportBusinessService.suggestWork(
                named.copy(detection = named.detection.copy(folderTitle = "KINGDOM")),
                listOf(work, entry("Other", emptyList())),
            )
        assertEquals(work.libraryId to SuggestionLayer.MIHON, suggestion)
        assertNull(named.assignment)

        val assigned = ChapterImportBusinessService.assignWork(named, work)
        assertEquals(ImportAssignment(work.libraryId, "c45", AssignmentOrigin.USER), assigned.assignment)
        val picked = ChapterImportBusinessService.chooseChapter(assigned, work, "c46")
        assertEquals("c46", ChapterImportBusinessService.assignWork(picked, work).assignment?.chapterId)
        assertNull(ChapterImportBusinessService.assignWork(item("b", "Cap. 99.cbz"), work).assignment?.chapterId)
    }

    @Test
    fun `a work is suggested by an alternative name only when no other shares it`() {
        fun named(
            title: String,
            vararg others: String,
        ) = entry(title, emptyList()).copy(metadata = WorkMetadata(title, null, alternativeTitles = others.toList()))

        fun suggestion(
            series: String,
            vararg works: LibraryEntry,
        ) = ChapterImportBusinessService
            .suggestWork(item("a", "a.cbz", detection = ImportDetection(chapterName = "a", comicSeries = series)), works.toList())
            ?.first
        val solo = named("Solo Leveling", "Na Honjaman", "Shared")
        val other = named("Other", "Shared")
        assertEquals(solo.libraryId, suggestion("na honjaman", solo, other))
        assertNull(suggestion("Shared", solo, other))
        // A work with that name comes before the ones that only have it as an alternative.
        val shown = named("Shared")
        assertEquals(shown.libraryId, suggestion("shared", solo, other, shown))
    }

    @Test
    fun `the number of an item is read without any name of its work`() {
        val renamed =
            entry("Nível máximo", listOf(LibraryChapter(chapter("c12", "12"), 1, 1)))
                .copy(metadata = WorkMetadata("Level 99", null, titleChosen = true, alternativeTitles = listOf("Level 99")))
        assertEquals("c12", ChapterImportBusinessService.assignWork(item("a", "Level 99 12.cbz"), renamed).assignment?.chapterId)
        assertEquals("c12", ChapterImportBusinessService.assignWork(item("b", "Nível Máximo 12.cbz"), renamed).assignment?.chapterId)
    }

    @Test
    fun `a chapter replaced by reposts resolves to the version listed now`() {
        val work =
            entry(
                "Reposted",
                listOf(
                    LibraryChapter(chapter("old", "5"), 1, 1, availableAtSource = false, supersededBy = "middle"),
                    LibraryChapter(chapter("middle", "5"), 1, 1, availableAtSource = false, supersededBy = "new"),
                    LibraryChapter(chapter("new", "5"), 1, 1),
                    LibraryChapter(chapter("loop-a", "6"), 1, 1, supersededBy = "loop-b"),
                    LibraryChapter(chapter("loop-b", "6"), 1, 1, supersededBy = "loop-a"),
                ),
            )
        assertEquals("new", ChapterImportBusinessService.currentVersion(work, "old")?.id)
        assertEquals("new", ChapterImportBusinessService.currentVersion(work, "new")?.id)
        assertEquals("loop-b", ChapterImportBusinessService.currentVersion(work, "loop-a")?.id)
        assertNull(ChapterImportBusinessService.currentVersion(work, "unknown"))
    }

    @Test
    fun `duplicates of one chapter and pending marked items block the confirmation`() {
        val target = ImportAssignment("lib", "c12", AssignmentOrigin.USER)
        val first = item("a", "a.cbz").copy(assignment = target)
        val second = item("b", "b.cbz").copy(assignment = target)
        assertEquals(setOf("a", "b"), ChapterImportBusinessService.conflicts(listOf(first, second)))
        assertEquals(setOf(Blocker.CONFLICTS), ChapterImportBusinessService.blockers(listOf(first, second)))
        assertTrue(ChapterImportBusinessService.blockers(listOf(first, second.copy(marked = false))).isEmpty())
        assertEquals(setOf(Blocker.PENDING_ITEMS), ChapterImportBusinessService.blockers(listOf(first, item("c", "c.cbz"))))
        assertEquals(setOf(Blocker.NOTHING_MARKED), ChapterImportBusinessService.blockers(listOf(first.copy(marked = false))))
    }

    @Test
    fun `a work without the chapter fills in a local one the user may change, and local numbers conflict`() {
        val work = entry("Kingdom", listOf(LibraryChapter(chapter("c45", "45"), 1, 1)))
        val assigned = ChapterImportBusinessService.assignWork(item("b", "Kingdom - Cap. 99.cbz"), work)
        assertNull(assigned.assignment?.chapterId)
        assertEquals(LocalChapterDraft("99", "Kingdom - Cap. 99"), assigned.assignment?.local)
        assertTrue(assigned.assigned)
        assertTrue(ChapterImportBusinessService.blockers(listOf(assigned)).isEmpty())

        // A local chapter the user wrote survives a later assignment of the same work.
        val renamed = ChapterImportBusinessService.chooseLocal(assigned, work, LocalChapterDraft("99.5", "Extra"))
        assertEquals(LocalChapterDraft("99.5", "Extra"), ChapterImportBusinessService.assignWork(renamed, work).assignment?.local)

        // Two local chapters with one number conflict; without a number they never do.
        val other = ChapterImportBusinessService.assignWork(item("c", "Cap. 99.cbz"), work)
        assertEquals(setOf("b", "c"), ChapterImportBusinessService.conflicts(listOf(assigned, other)))
        val unnumbered = ChapterImportBusinessService.assignWork(item("d", "extras.cbz"), work)
        assertEquals(LocalChapterDraft(null, "extras"), unnumbered.assignment?.local)
        assertTrue(ChapterImportBusinessService.conflicts(listOf(unnumbered, unnumbered.copy(id = "e"))).isEmpty())

        // An archive's ComicInfo title names its local chapter; a folder keeps its own name.
        val titled = item("t", "MANGA_#5 - file_5c45c1.cbz").let { it.copy(detection = it.detection.copy(comicTitle = " A Carta ")) }
        assertEquals("A Carta", ChapterImportBusinessService.localDraft(titled, null).name)
        val folder = item("f", "Obra/Cap 7", ImportItemKind.FOLDER).let { it.copy(detection = it.detection.copy(comicTitle = "A Carta")) }
        assertEquals("Cap 7", ChapterImportBusinessService.localDraft(folder, null).name)

        val local =
            ChapterImportBusinessService.localChapter(
                work,
                LocalChapterDraft("99", "Cap. 99"),
                "local-1",
                "key-1",
                1_000,
                ZoneOffset.UTC,
            )
        assertTrue(local.local)
        assertFalse(local.availableAtSource)
        assertEquals(
            listOf("source", "manga", "local-1", "key-1"),
            listOf(local.chapter.reference.sourceId, local.chapter.mangaId, local.id, local.key),
        )
        assertEquals("99", local.chapter.canonicalNumber?.text)
    }

    @Test
    fun `drafts, the queue and the history are told apart by the session state`() {
        val drafts = ImportSessionState.entries.filter { it.draft }
        val queue = ImportSessionState.entries.filter { it.queued }
        val history = ImportSessionState.entries.filter { it.finished }
        assertEquals(listOf(ImportSessionState.UPLOADING, ImportSessionState.ANALYZING, ImportSessionState.REVIEW), drafts)
        assertEquals(listOf(ImportSessionState.QUEUED, ImportSessionState.APPLYING, ImportSessionState.PAUSED), queue)
        assertEquals(listOf(ImportSessionState.DONE, ImportSessionState.CANCELLED), history)
        // Drafts and the queue keep their files; only idle drafts expire, never a confirmed import.
        assertEquals(drafts + queue, ImportSessionState.entries.filter { it.open })
        assertEquals(listOf(ImportSessionState.UPLOADING, ImportSessionState.REVIEW), ImportSessionState.entries.filter { it.expires })
        assertEquals(listOf(ImportSessionState.QUEUED, ImportSessionState.APPLYING), ImportSessionState.entries.filter { it.pausable })
        assertEquals(queue, ImportSessionState.entries.filter { it.cancellable })
    }

    @Test
    fun `the pending space limit defaults to 100 GiB and is never below the session limit`() {
        val gib = ImportSettings.GIB
        assertEquals(100 * gib, ImportSettings().maxPendingBytes)
        // A session limit above the default keeps the pending limit at least as large.
        assertEquals(200 * gib, ImportSettings(2 * gib, 200 * gib, 10).maxPendingBytes)
        assertEquals(20 * gib, ImportSettings(2 * gib, 20 * gib, 10, 20 * gib).maxPendingBytes)
        assertThrows<IllegalArgumentException> { ImportSettings(2 * gib, 20 * gib, 10, 19 * gib) }
        assertThrows<IllegalArgumentException> { ImportSettings(2 * gib, 20 * gib, 10, ImportSettings.MAX_SESSION_BYTES + 1) }
    }
}
