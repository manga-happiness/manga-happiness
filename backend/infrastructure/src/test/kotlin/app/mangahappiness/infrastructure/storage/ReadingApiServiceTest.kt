package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.ReadingApiFailure
import app.mangahappiness.application.models.ChapterVerification
import app.mangahappiness.application.models.CopyState
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.models.ReadingCatalog
import app.mangahappiness.application.models.ReadingPages
import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionRuleEntry
import app.mangahappiness.application.models.RealTimeConversionSettings
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.services.DownloadCandidateReconciliationService
import app.mangahappiness.application.services.ReadingApiService
import app.mangahappiness.application.services.RealTimeImageConversion
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadCandidate
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.storage.exposed.adapters.DownloadedChapterRecords
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.JobsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The reading API reads the library and verified downloads from local data only. */
@WithPersistence
class ReadingApiServiceTest {
    @TempDir lateinit var directory: Path
    private var clock = 1_000L

    private lateinit var fixture: PersistenceFixture
    private lateinit var queue: BusinessRepositories
    private lateinit var library: LibraryRepository
    private lateinit var covers: LibraryCoverStore
    private val owner = "00000000-0000-0000-0000-000000000001"
    private lateinit var service: ReadingApiService

    /** The real-time conversion the service serves pages through; none unless a test sets it before [open]. */
    private var conversion: RealTimeImageConversion? = null
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath(NOFOLLOW_LINKS) }

    private fun open(vararg sources: String = arrayOf("source")) {
        fixture = PersistenceFixture(directory.resolve("business.sqlite"))
        sources.forEach { fixture.installFixtureSource(it) }
        queue = BusinessRepositories(fixture)
        library = fixture.bean()
        covers = fixture.bean()
        val personal = fixture.bean<PersonalLibraryStore>()
        fixture.bean<UserStore>().create(User(owner, Username.parse("reader"), UserRole.READER, false, 1, 1, 1), "hash")
        personal.setAutoAdd(owner, true)
        service = ReadingApiService(library, covers, queue, LocalChapterOutputReader(downloads), personal, conversion)
    }

    private fun snapshot(
        sourceId: String,
        mangaId: String,
        title: String,
        chapters: List<Pair<String, String?>> = emptyList(),
    ) = CatalogSnapshot(
        MangaDetails(
            Manga(SourceReference(sourceId, mangaId, "{}"), title, null, "About $title", listOf("Action"), "ongoing"),
            chapters.map { (id, number) ->
                Chapter(SourceReference(sourceId, id, """{"id":"$id"}"""), mangaId, "Chapter $id", number, "2026-01-0${id.last()}")
            },
            "fixture-a",
        ),
        10,
    )

    private fun png(
        width: Int,
        height: Int,
        seed: Int = 0,
    ): ByteArray = TestImages.png(width, height, seed)

    private fun sha256(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** Admits a download of the chapter and completes it with an output shaped like the processor's. */
    private fun complete(
        jobId: String,
        sourceId: String,
        mangaId: String,
        chapterId: String,
        cbz: Boolean = false,
        seed: Int = 0,
        pages: List<ByteArray>? = null,
        extension: String = "png",
    ): Pair<DownloadJob, List<ByteArray>> {
        val submitted =
            queue.submit(
                DownloadJob(
                    jobId,
                    sourceId,
                    mangaId,
                    chapterId,
                    "Job title",
                    "Job chapter $chapterId",
                    SourceReference(sourceId, chapterId, """{"id":"$chapterId"}"""),
                    OutputOptions(cbz, false, 100),
                    createdAt = ++clock,
                    updatedAt = clock,
                    sourceRevision = "fixture-a",
                    chapterNumber = chapterId.filter(Char::isDigit).ifEmpty { null },
                ),
            )
        val images = pages ?: listOf(png(30, 40, seed), png(50, 20, seed + 1))
        val output = output(jobId, cbz, images, extension)
        assertTrue(
            queue.updateJob(
                submitted.copy(
                    status = JobStatus.COMPLETED,
                    sourcePageCount = images.size,
                    outputFileCount = images.size,
                    updatedAt = ++clock,
                ),
            ),
        )
        val completed = checkNotNull(queue.job(jobId))
        queue.downloadedBy(completed, downloads.relativize(output).joinToString("/"))
        return completed to images
    }

    private fun output(
        jobId: String,
        cbz: Boolean,
        images: List<ByteArray>,
        extension: String = "png",
    ): Path {
        val folder = Files.createDirectories(downloads.resolve("library/manga-title-12345678")).resolve("chapter-chapter-$jobId")
        val files = images.mapIndexed { page, bytes -> "%06d__000000.$extension".format(page) to bytes }
        val manifest =
            JsonValues
                .encode(
                    mapOf(
                        "version" to 1,
                        "downloadId" to jobId,
                        "sourcePageCount" to images.size,
                        "outputFileCount" to images.size,
                        "options" to mapOf("saveAsCbz" to cbz, "splitTallImages" to false, "splitTargetHeightPx" to 100),
                        "files" to
                            files.mapIndexed { page, (name, bytes) ->
                                mapOf("page" to page, "part" to 0, "name" to name, "bytes" to bytes.size, "checksum" to sha256(bytes))
                            },
                    ),
                ).toByteArray()
        if (!cbz) {
            Files.createDirectories(folder)
            files.forEach { (name, bytes) -> Files.write(folder.resolve(name), bytes) }
            Files.write(folder.resolve("manifest.json"), manifest)
            return folder
        }
        val archive = folder.resolveSibling("${folder.fileName}.cbz")
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            (files + ("manifest.json" to manifest)).forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return archive
    }

    private fun failure(block: () -> Unit) = assertThrows<ReadingApiFailure> { block() }.code

    /** The output of the downloaded chapter [id] (or of the job that produced it), under the download folder. */
    private fun path(id: String): Path = downloads.resolve(checkNotNull(queue.downloaded(id)).relativePath)

    private fun names(entry: LibraryEntry) = service.chapters(owner, entry.libraryId).map { it.name }

    @Test
    fun `the catalog lists library works by title with search, stable pages and local covers only`() {
        open()
        val titles = listOf("Gamma", "beta", "alpha", "Ágape", "Alpha")
        val entries = titles.mapIndexed { index, title -> library.add(snapshot("source", "manga-$index", title)) }

        val first = service.catalog(owner, null, 1, 2)
        assertEquals(listOf("Ágape", "Alpha"), first.works.map { it.title })
        assertTrue(first.hasNextPage)
        val second = service.catalog(owner, null, 2, 2)
        assertEquals(listOf("alpha", "beta"), second.works.map { it.title })
        assertTrue(second.hasNextPage)
        val third = service.catalog(owner, null, 3, 2)
        assertEquals(listOf("Gamma"), third.works.map { it.title })
        assertFalse(third.hasNextPage)
        assertEquals(emptyList<Any>(), service.catalog(owner, null, 4, 2).works)
        // The same request answers the same order.
        assertEquals(first.works.map { it.libraryId }, service.catalog(owner, null, 1, 2).works.map { it.libraryId })

        assertEquals(listOf("Ágape"), service.catalog(owner, "AGA", 1, 20).works.map { it.title })
        assertEquals(listOf("Alpha", "alpha"), service.catalog(owner, " alph ", 1, 20).works.map { it.title })
        assertEquals(5, service.catalog(owner, "   ", 1, 20).works.size)
        assertEquals(emptyList<Any>(), service.catalog(owner, "nothing", 1, 20).works)
        listOf(0 to 20, 1 to 0, 1 to 101).forEach { (page, size) ->
            assertEquals(ReadingApiFailure.INVALID_REQUEST, failure { service.catalog(owner, null, page, size) })
        }
        assertEquals(ReadingApiFailure.INVALID_REQUEST, failure { service.catalog(owner, "x".repeat(201), 1, 20) })

        // A work without a stored cover or downloads: its details and an empty chapter list.
        val bare = entries.first()
        val work = service.work(owner, bare.libraryId)
        assertNull(work.cover)
        assertEquals("About Gamma", work.entry.snapshot.details.manga.description)
        assertEquals(ReadingApiFailure.COVER_NOT_FOUND, failure { service.cover(owner, bare.libraryId) })
        assertEquals(emptyList<Any>(), service.chapters(owner, bare.libraryId))
        assertEquals(ReadingApiFailure.MANGA_NOT_FOUND, failure { service.work(owner, "lib-unknown") })
        assertEquals(ReadingApiFailure.MANGA_NOT_FOUND, failure { service.chapters(owner, "lib-unknown") })

        val bytes = png(8, 8)
        assertNotNull(covers.save(bare.libraryId, bare.bindingRevision, "image/png", bytes, null))
        assertNotNull(service.work(owner, bare.libraryId).cover)
        val cover = service.cover(owner, bare.libraryId)
        assertEquals("image/png", cover.contentType)
        assertArrayEquals(bytes, cover.open().use { it.readAllBytes() })
        assertNotNull(
            service
                .catalog(owner, "gamma", 1, 20)
                .works
                .single()
                .cover,
        )
    }

    @Test
    fun `the downloaded filter lists only works that own a downloaded chapter, before searching pages`() {
        open()
        val alpha = library.add(snapshot("source", "alpha", "Alpha", listOf("a1" to "1")))
        val beta = library.add(snapshot("source", "beta", "Beta"))
        val gamma = library.add(snapshot("source", "gamma", "Gamma", listOf("g1" to "1")))
        val delta = library.add(snapshot("source", "delta", "Delta", listOf("d1" to "1", "d2" to "2")))
        val epsilon = library.add(snapshot("source", "epsilon", "Epsilon", listOf("e1" to "1")))
        complete("job-a1", "source", "alpha", "a1")
        // Gamma's only download lost its manifest outside the platform: its record still counts.
        complete("job-g1", "source", "gamma", "g1")
        Files.delete(path("job-g1").resolve("manifest.json"))
        // Delta has one invalid and one valid download.
        complete("job-d1", "source", "delta", "d1")
        Files.delete(path("job-d1").resolve("manifest.json"))
        complete("job-d2", "source", "delta", "d2", cbz = true)
        // Epsilon's download predates the links: it belongs to the work by its upstream identity.
        val (unlinked, _) = complete("job-e1", "source", "epsilon", "e1")
        unlink(unlinked.id)

        fun titles(catalog: ReadingCatalog) = catalog.works.map { it.title }

        assertEquals(listOf("Alpha", "Beta", "Delta", "Epsilon", "Gamma"), titles(service.catalog(owner, null, 1, 20)))
        assertEquals(titles(service.catalog(owner, null, 1, 20)), titles(service.catalog(owner, null, 1, 20, downloadedOnly = false)))
        val downloaded = service.catalog(owner, null, 1, 20, downloadedOnly = true)
        assertEquals(listOf("Alpha", "Delta", "Epsilon", "Gamma"), titles(downloaded))
        assertFalse(downloaded.hasNextPage)
        // The filter and the chapter list both come from the records, so they agree for every work...
        for (entry in listOf(alpha, beta, gamma, delta, epsilon)) {
            assertEquals(
                entry.libraryId in downloaded.works.map { it.libraryId },
                service.chapters(owner, entry.libraryId).isNotEmpty(),
                entry.snapshot.details.manga.title,
            )
        }
        // ...and a chapter whose output lost its manifest is listed, with no pages to read.
        val lost = service.chapters(owner, gamma.libraryId).single()
        assertEquals(ReadingApiFailure.CHAPTER_NOT_FOUND, failure { service.pages(owner, lost.id) })

        // Pages and hasNextPage count only the filtered works, in the catalog's order.
        val first = service.catalog(owner, null, 1, 3, downloadedOnly = true)
        assertEquals(listOf("Alpha", "Delta", "Epsilon"), titles(first))
        assertTrue(first.hasNextPage)
        val second = service.catalog(owner, null, 2, 3, downloadedOnly = true)
        assertEquals(listOf("Gamma"), titles(second))
        assertFalse(second.hasNextPage)
        assertEquals(emptyList<Any>(), service.catalog(owner, null, 3, 3, downloadedOnly = true).works)

        // Combined with the title search.
        assertEquals(listOf("Beta", "Delta"), titles(service.catalog(owner, "TA", 1, 20)))
        assertEquals(listOf("Delta"), titles(service.catalog(owner, "TA", 1, 20, downloadedOnly = true)))
        assertEquals(emptyList<Any>(), service.catalog(owner, "beta", 1, 20, downloadedOnly = true).works)
        assertEquals(ReadingApiFailure.INVALID_REQUEST, failure { service.catalog(owner, null, 0, 20, downloadedOnly = true) })
    }

    @Test
    fun `the downloaded filter never opens an output`() {
        open()
        library.add(snapshot("source", "alpha", "Alpha", listOf("a1" to "1")))
        library.add(snapshot("source", "beta", "Beta"))
        complete("job-a1", "source", "alpha", "a1")
        val unreadable =
            object : ChapterOutputReader {
                override fun images(chapter: DownloadedChapter): List<OutputImage> = error("opened ${chapter.id}")

                override fun open(
                    chapter: DownloadedChapter,
                    index: Int,
                ): ReaderImageContent = error("opened ${chapter.id}")

                override fun verify(chapter: DownloadedChapter): ChapterVerification = error("opened ${chapter.id}")

                override fun inspect(chapter: DownloadedChapter): CopyState = error("opened ${chapter.id}")
            }
        val filtered = ReadingApiService(library, covers, queue, unreadable, fixture.bean(), null)
        assertEquals(
            listOf("Alpha"),
            filtered.catalog(owner, null, 1, 20, downloadedOnly = true).works.map { it.title },
        )
    }

    @Test
    fun `the catalog reads only database columns, never the works' snapshots or the cover files`() {
        open()
        val entry = library.add(snapshot("source", "alpha", "Alpha", listOf("a1" to "1")))
        library.add(snapshot("source", "beta", "Beta"))
        complete("job-a1", "source", "alpha", "a1")
        assertNotNull(covers.save(entry.libraryId, entry.bindingRevision, "image/png", png(8, 8), null))
        val personal = fixture.bean<PersonalLibraryStore>()
        val columnsOnly =
            object : PersonalLibraryStore by personal {
                override fun works(owner: String): List<LibraryEntry> = error("parsed every work")
            }
        val recordsOnly =
            object : LibraryCoverStore by covers {
                override fun cover(libraryId: String) = error("looked at a cover file")

                override fun covers() = error("looked at every cover file")

                override fun covers(libraryIds: Collection<String>) = error("looked at cover files")
            }
        val wholeLibrary =
            object : LibraryRepository by library {
                override fun library(): List<LibraryEntry> = error("read the whole library")

                override fun entriesById(libraryIds: Collection<String>): Map<String, LibraryEntry> = error("read works whole")
            }
        val catalog = ReadingApiService(wholeLibrary, recordsOnly, queue, LocalChapterOutputReader(downloads), columnsOnly, null)
        val found = catalog.catalog(owner, "alp", 1, 20, downloadedOnly = true).works.single()
        assertEquals("Alpha", found.title)
        assertNotNull(found.cover)
        assertEquals(listOf("Alpha", "Beta"), catalog.catalog(owner, null, 1, 20).works.map { it.title })
    }

    @Test
    fun `a work's chapters, pages and images read only its own downloads, never the whole library`() {
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("ch1" to "1")))
        library.add(snapshot("source", "other", "Other", listOf("o1" to "1")))
        val (_, images) = complete("job-ch1", "source", "manga", "ch1", cbz = true)
        complete("job-o1", "source", "other", "o1")
        val withoutLibrary =
            object : LibraryRepository by library {
                override fun library(): List<LibraryEntry> = error("read the whole library")
            }
        val withoutAll =
            object : DownloadedChapterStore by queue {
                override fun all(): List<DownloadedChapter> = error("read every downloaded chapter")
            }
        val reading = ReadingApiService(withoutLibrary, covers, withoutAll, LocalChapterOutputReader(downloads), fixture.bean(), null)
        val chapter = reading.chapters(owner, entry.libraryId).single()
        val page = reading.pages(owner, chapter.id).pages.first()
        reading.image(owner, chapter.id, page.id).use { assertArrayEquals(images.first(), it.input.readAllBytes()) }
    }

    @Test
    fun `chapters come only from verified downloads of the entry, in reading order, with stable ids`() {
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("ch3" to "3", "ch2" to "2", "ch1" to "1")))
        val other = library.add(snapshot("source", "other", "Other", listOf("ch1" to "1")))
        val (folderJob, folderImages) = complete("job-folder", "source", "manga", "ch1")
        complete("job-cbz", "source", "manga", "ch2", cbz = true)
        val (broken, _) = complete("job-broken", "source", "manga", "ch3")
        val manifest = path(broken.id).resolve("manifest.json")
        Files.write(manifest, Files.readAllBytes(manifest).dropLast(5).toByteArray())
        complete("job-other", "source", "other", "ch1")
        val jobs = queue.jobs().size

        // The list comes from the records, in reading order by number: ch3 is listed although its
        // manifest is invalid, and its pages are refused when read.
        assertEquals(listOf("Chapter ch1", "Chapter ch2", "Chapter ch3"), names(entry))
        assertEquals(listOf("Chapter ch1"), names(other))
        val chapters = service.chapters(owner, entry.libraryId)
        assertEquals(listOf("1", "2", "3"), chapters.map { it.number })
        assertEquals("2026-01-01", chapters.first().uploadedAt)
        assertEquals(listOf(2, 2, 2), chapters.map { it.pageCount })
        assertEquals(ReadingApiFailure.CHAPTER_NOT_FOUND, failure { service.pages(owner, chapters[2].id) })
        assertNotEquals(chapters.first().id, service.chapters(owner, other.libraryId).single().id)
        val ch1 = chapters[0].id
        val ch2 = chapters[1].id
        assertFalse(ch1.contains("job-"), "the chapter id must not name a job")

        // Folder and CBZ: ordered pages with their sizes, and the verified bytes with their type.
        for ((id, cbz) in listOf(ch1 to false, ch2 to true)) {
            val pages = service.pages(owner, id)
            assertEquals(id, pages.chapterId)
            assertEquals(listOf(0, 1), pages.pages.map { it.index })
            assertEquals(listOf(30 to 40, 50 to 20), pages.pages.map { it.width to it.height }, "cbz=$cbz")
            assertTrue(pages.pages.all { it.contentType == "image/png" })
            assertTrue(pages.pages.none { it.id.contains("job") })
        }
        val pages = service.pages(owner, ch1)
        service.image(owner, ch1, pages.pages[1].id).use { image ->
            assertEquals("image/png", image.contentType)
            assertEquals(folderImages[1].size.toLong(), image.contentLength)
            assertArrayEquals(folderImages[1], image.input.readAllBytes())
        }
        assertEquals(ReadingApiFailure.PAGE_NOT_FOUND, failure { service.image(owner, ch1, pages.version + "-9") })
        assertEquals(ReadingApiFailure.PAGE_NOT_FOUND, failure { service.image(owner, ch1, "nonsense") })
        listOf("x", "c", "c!!", "c" + "A".repeat(10), ch1.dropLast(1)).forEach {
            assertEquals(ReadingApiFailure.CHAPTER_NOT_FOUND, failure { service.pages(owner, it) }, it)
        }

        // A replacement keeps the chapter id; links of the old version are refused.
        val (_, newer) = complete("job-replacement", "source", "manga", "ch1", seed = 7)
        val replaced = service.pages(owner, ch1)
        assertEquals(ch1, service.chapters(owner, entry.libraryId).first().id)
        assertNotEquals(pages.version, replaced.version)
        assertEquals(ReadingApiFailure.STALE_PAGE, failure { service.image(owner, ch1, pages.pages[0].id) })
        service.image(owner, ch1, replaced.pages[0].id).use { assertArrayEquals(newer[0], it.input.readAllBytes()) }
        // The chapter has one downloaded chapter: the replaced one is gone even if its files are still there,
        // and the reconciliation of the migration is the only place that falls back to an older copy.
        assertNull(queue.downloaded(folderJob.id))
        Files.delete(path("job-replacement").resolve("manifest.json"))
        assertEquals(listOf("Chapter ch1", "Chapter ch2", "Chapter ch3"), names(entry))
        assertEquals(ReadingApiFailure.CHAPTER_NOT_FOUND, failure { service.pages(owner, ch1) })

        // A chapter whose files were deleted stays listed by its record and has no pages to read.
        Files.delete(path("job-cbz"))
        assertEquals(listOf("Chapter ch1", "Chapter ch2", "Chapter ch3"), names(entry))
        assertEquals(ReadingApiFailure.CHAPTER_NOT_FOUND, failure { service.pages(owner, ch2) })

        // Leaving the library refuses saved links even though files remain.
        val kept = service.chapters(owner, other.libraryId).single()
        val keptPage =
            service
                .pages(owner, kept.id)
                .pages
                .first()
                .id
        val otherFiles = path("job-other")
        checkNotNull(queue.downloaded("job-other")).let { queue.delete(it.id, it.relativePath) }
        library.removeById(other.libraryId)
        assertTrue(Files.exists(otherFiles))
        assertEquals(ReadingApiFailure.MANGA_NOT_FOUND, failure { service.chapters(owner, other.libraryId) })
        assertEquals(ReadingApiFailure.CHAPTER_NOT_FOUND, failure { service.pages(owner, kept.id) })
        assertEquals(ReadingApiFailure.CHAPTER_NOT_FOUND, failure { service.image(owner, kept.id, keptPage) })

        // Reading admitted nothing.
        assertEquals(jobs + 1, queue.jobs().size)
    }

    @Test
    fun `migrated, detached and unlinked downloads stay with the one entry that provably owns them`() {
        open("a", "b")
        val entry = library.add(snapshot("a", "m", "Work", listOf("c1" to "1")))
        complete("job-a1", "a", "m", "c1")
        val before = service.chapters(owner, entry.libraryId).single().id

        val migrated =
            library.migrate(
                entry.libraryId,
                entry.bindingRevision,
                snapshot("b", "n", "Work B", listOf("d4" to "4")),
                "fixture-a",
            )
        assertEquals(entry.libraryId, migrated.libraryId)
        complete("job-b1", "b", "n", "d4")
        assertEquals(setOf("c1", "d4"), chapterIds(entry))
        assertEquals(before, service.chapters(owner, entry.libraryId).first { it.name.endsWith("c1") }.id)
        assertEquals(listOf("Work B"), service.catalog(owner, "work", 1, 20).works.map { it.title })

        // Downloads without a library link: by the current binding and by the alias of the original work.
        val (unlinked, _) = complete("job-b2", "b", "n", "d5")
        val (aliased, _) = complete("job-a2", "a", "m", "c2")
        unlink(unlinked.id, aliased.id)
        assertEquals(setOf("c1", "c2", "d4", "d5"), chapterIds(entry))

        // Another work later bound to the original identity takes the unlinked download it adopts, and
        // makes a later unlinked download of that identity ambiguous: it belongs to neither.
        val rival = library.add(snapshot("a", "m", "Rival"))
        assertEquals(setOf("c1", "d4", "d5"), chapterIds(entry))
        assertEquals(setOf("c2"), chapterIds(rival))
        // The downloaded filter follows the same ownership: the rival owns only an unlinked download.
        assertEquals(
            listOf("Rival", "Work B"),
            service.catalog(owner, null, 1, 20, downloadedOnly = true).works.map { it.title },
        )
        val (ambiguous, _) = complete("job-a3", "a", "m", "c3")
        unlink(ambiguous.id)
        assertFalse("c3" in chapterIds(entry))
        assertFalse("c3" in chapterIds(rival))

        // Detached from its source, the entry keeps its id and the downloads it owns.
        fixture.bind(entry.libraryId, null, null)
        assertNull(library.entryById(entry.libraryId)?.binding)
        assertEquals(setOf("c1", "d4", "d5"), chapterIds(entry))
        assertEquals(before, service.chapters(owner, entry.libraryId).first { it.name.endsWith("c1") }.id)
        assertEquals(
            "Work B",
            service
                .work(owner, entry.libraryId)
                .entry.snapshot.details.manga.title,
        )
    }

    @Test
    fun `a chapter is listed once per chapter key with an id that survives the source changing its ID`() {
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("old/c1" to "1", "c2" to "2")))
        complete("job-old", "source", "manga", "old/c1")
        val id = service.chapters(owner, entry.libraryId).single().id
        assertTrue(id.startsWith("k"))
        // A link saved before the chapter keys named the chapter by its source identity.
        val legacy =
            "c" +
                Base64
                    .getUrlEncoder()
                    .withoutPadding()
                    .encodeToString("${entry.libraryId}\u0000source\u0000manga\u0000old/c1".toByteArray())
        val version = service.pages(owner, id).version
        assertEquals(version, service.pages(owner, legacy).version)

        // The source lists the chapter under a new ID: the same chapter, the same id, the same download.
        val changed = snapshot("source", "manga", "Work", listOf("c1" to "1", "c2" to "2"))
        assertTrue(library.refreshSnapshot(entry.identity, entry.membershipRevision, changed).published)
        val after = service.chapters(owner, entry.libraryId).single()
        assertEquals(id, after.id)
        assertEquals("Chapter c1", after.name)
        assertEquals(version, service.pages(owner, id).version)
        assertEquals(version, service.pages(owner, legacy).version)

        // Downloading the current version keeps one chapter and its id; the newer download is read.
        complete("job-new", "source", "manga", "c1", seed = 5)
        assertEquals(listOf(id), service.chapters(owner, entry.libraryId).map { it.id })
        assertNotEquals(version, service.pages(owner, id).version)
        assertEquals(service.pages(owner, id).version, service.pages(owner, legacy).version)
        assertEquals(ReadingApiFailure.CHAPTER_NOT_FOUND, failure { service.pages(owner, "k" + id.drop(1).dropLast(2)) })
    }

    @Test
    fun `a download migrated from its job keeps the chapter id, content version and download date`() {
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("ch1" to "1")))
        val key = checkNotNull(entry.chapter("ch1")?.key)
        // An installation from before downloaded chapters: the job's output, recorded by absolute path under
        // another download folder, and a manifest that names only the job.
        val images = listOf(png(30, 40), png(50, 20, 1))
        val output = output("job-legacy", false, images)
        fixture.write {
            DownloadedChapterRecords.insertCandidate(
                DownloadCandidate(
                    DownloadedOutputs.chapter("job-legacy", "", "ch1", libraryId = entry.libraryId, key = key, createdAt = 777),
                    "/old/downloads/${downloads.relativize(output).joinToString("/")}",
                    700,
                    1,
                ),
            )
        }
        DownloadCandidateReconciliationService(fixture.bean(), LocalChapterOutputReader(downloads)).run()

        val chapter = service.chapters(owner, entry.libraryId).single()
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString("${entry.libraryId}\u0000$key".toByteArray())
        assertEquals("k$encoded", chapter.id)
        assertEquals(777L, chapter.downloadedAt)
        // The version of the job's output, as it is computed from the job: its id and every served image.
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("v2\u0000job-legacy".toByteArray())
        images.forEachIndexed { index, bytes ->
            val (width, height) = listOf(30 to 40, 50 to 20)[index]
            digest.update("\u0000${sha256(bytes)}:image/png:${width}x$height".toByteArray())
        }
        assertEquals(HexFormat.of().formatHex(digest.digest()).take(16), service.pages(owner, chapter.id).version)
    }

    @Test
    fun `the content version and page ids stay when the output moves between a folder and a CBZ`() {
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("ch1" to "1")))
        val (job, images) = complete("job-moved", "source", "manga", "ch1")
        val id = service.chapters(owner, entry.libraryId).single().id
        val folder = service.pages(owner, id)
        val listed = pageList(folder)

        // The same chapter as a CBZ: the same images in the same order, only the container (and its option) changed.
        val previous = path(job.id)
        relocate(job.id, output(job.id, cbz = true, images), OutputFormat.CBZ)
        delete(previous)
        val archive = service.pages(owner, id)
        assertEquals(folder.version, archive.version)
        assertEquals(listed, pageList(archive))
        // A page link issued while it was a folder reads the same bytes from the CBZ.
        service.image(owner, id, folder.pages[1].id).use { assertArrayEquals(images[1], it.input.readAllBytes()) }

        // And back to a folder.
        val cbz = path(job.id)
        relocate(job.id, output(job.id, cbz = false, images), OutputFormat.FOLDER)
        Files.delete(cbz)
        assertEquals(listed, pageList(service.pages(owner, id)))

        // Converting the images (same sizes, another format) is new content: a new version, and old links are stale.
        delete(path(job.id))
        val converted = listOf(TestImages.jpegHeader(30, 40), TestImages.jpegHeader(50, 20))
        relocate(job.id, output(job.id, cbz = false, converted, extension = "jpg"), OutputFormat.FOLDER)
        val after = service.pages(owner, id)
        assertEquals(folder.pages.map { it.width to it.height }, after.pages.map { it.width to it.height })
        assertTrue(after.pages.all { it.contentType == "image/jpeg" })
        assertNotEquals(folder.version, after.version)
        assertEquals(ReadingApiFailure.STALE_PAGE, failure { service.image(owner, id, folder.pages[0].id) })
    }

    /** The chapter id, version and every page (id, index, size and type) a page list answers. */
    private fun pageList(pages: ReadingPages) =
        Triple(pages.chapterId, pages.version, pages.pages.map { listOf(it.id, it.index, it.width, it.height, it.contentType) })

    /** Points downloaded chapter [id] at [output], as a container conversion would. */
    private fun relocate(
        id: String,
        output: Path,
        format: OutputFormat,
    ) = fixture.persistence.db.write {
        val changed =
            DownloadedChaptersTable.update({ DownloadedChaptersTable.downloadId eq id }) {
                it[relativePath] = downloads.relativize(output).joinToString("/")
                it[DownloadedChaptersTable.format] = format.name
            }
        check(changed == 1)
    }

    private fun delete(folder: Path) {
        Files.list(folder).use { files -> files.toList().forEach(Files::delete) }
        Files.delete(folder)
    }

    private fun chapterIds(entry: LibraryEntry) = names(entry).map { it.substringAfterLast(' ') }.toSet()

    private fun unlink(vararg jobIds: String) =
        fixture.persistence.db.write {
            jobIds.forEach { job ->
                val changed = JobsTable.update({ JobsTable.externalId eq job }) { it[libraryId] = null }
                check(changed == 1)
                // A download from before the links: its downloaded chapter has neither a work nor a key.
                val unlinked =
                    DownloadedChaptersTable.update({ DownloadedChaptersTable.downloadId eq job }) {
                        it[DownloadedChaptersTable.libraryId] = null
                        it[chapterKey] = null
                    }
                check(unlinked == 1)
            }
        }

    @Test
    fun `variants of one chapter number are listed once, as the one downloaded last`() {
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("v224b" to "224", "v224a" to "224", "c1" to "1")))
        complete("job-224a", "source", "manga", "v224a")
        val older = service.chapters(owner, entry.libraryId).single { it.number == "224" }
        complete("job-224b", "source", "manga", "v224b", seed = 9)
        val listed = service.chapters(owner, entry.libraryId)
        assertEquals(1, listed.count { it.number == "224" })
        val shown = listed.single { it.number == "224" }
        assertEquals("Chapter v224b", shown.name)
        // A number has one download, which the saved id of the other variant reads too.
        assertEquals(service.pages(owner, shown.id).version, service.pages(owner, older.id).version)
        assertEquals(1, queue.all().size)
    }

    /** The saved real-time rules the conversion reads; [save] replaces them as their administration would. */
    private class Rules : RealTimeConversionStore {
        @Volatile var settings = RealTimeConversionSettings(1, 2, emptyList())

        override fun settings(): RealTimeConversionSettings = settings

        override fun replace(
            expectedRevision: Long,
            rules: List<RealTimeConversionRuleEdit>,
            slots: Int,
            convertOpdsArchives: Boolean?,
        ): RealTimeConversionSettings = error("The reading API never saves rules")
    }

    private val rules = Rules()
    private val conversions by lazy { directory.resolve("conversions") }

    /** Serves the pages through a real-time conversion over [engine], with the rules of [rules]. */
    private fun converting(engine: ImageEngine): RealTimeImageConversion =
        RealTimeImageConversion(
            rules,
            testWriter(engine),
            HeaderImageInspector(),
            LocalRealTimeConversionFiles(conversions).also { it.prepare() },
            RecordingWorkLog(),
        ).also { conversion = it }

    private fun save(vararg saved: RealTimeConversionRule) {
        rules.settings =
            RealTimeConversionSettings(
                rules.settings.revision + 1,
                2,
                saved.mapIndexed { index, rule -> RealTimeConversionRuleEntry("rule-$index", 1, rule) },
            )
        checkNotNull(conversion).invalidate()
    }

    private fun rule(
        encoding: ImageEncoding,
        sources: Set<ImageFormat> = ImageConversionTarget.ALL_SOURCE_FORMATS,
        consumers: Set<ImageConsumer> = setOf(ImageConsumer.READING_API),
    ) = RealTimeConversionRule(
        true,
        consumers,
        ImageOriginScope.ALL,
        RealTimeConversionTarget.Convert(ImageConversionTarget(encoding, sources)),
    )

    /**
     * The content version as it was computed before real-time conversions (the downloaded chapter, and
     * every image's checksum, stored type and size), with `:<token>` after each image in [tokens].
     */
    private fun formula(
        downloadId: String,
        images: List<ByteArray>,
        type: String,
        tokens: List<String> = images.map { "" },
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("v2\u0000$downloadId".toByteArray())
        images.forEachIndexed { index, bytes ->
            val (width, height) = checkNotNull(ImageHeaders.dimensions(bytes))
            val token = tokens[index].let { if (it.isEmpty()) "" else ":$it" }
            digest.update("\u0000${sha256(bytes)}:$type:${width}x$height$token".toByteArray())
        }
        return HexFormat.of().formatHex(digest.digest()).take(16)
    }

    @Test
    fun `without a rule that converts its pages, a chapter keeps the version and page ids from before real-time conversions`() {
        val engine = FakeImageEngine()
        converting(engine)
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("ch1" to "1")))
        val (job, images) = complete("job-plain", "source", "manga", "ch1")
        val id = service.chapters(owner, entry.libraryId).single().id
        val before = service.pages(owner, id)
        assertEquals(formula(job.id, images, "image/png"), before.version)
        assertEquals(listOf("${before.version}-0", "${before.version}-1"), before.pages.map { it.id })

        // A rule for the web reader only does not decide how the reading API serves pages.
        save(rule(ImageEncoding.Webp(80), consumers = setOf(ImageConsumer.WEB_READER)))
        assertEquals(pageList(before), pageList(service.pages(owner, id)))
        service.image(owner, id, before.pages[0].id).use {
            assertEquals("image/png", it.contentType)
            assertEquals("", it.encodingToken)
            assertArrayEquals(images[0], it.input.readAllBytes())
        }
        assertTrue(engine.renders.isEmpty())
    }

    @Test
    fun `a JPEG rule over a chapter of JPEG pages changes neither its version nor its page ids`() {
        val engine = FakeImageEngine()
        converting(engine)
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("ch1" to "1")))
        val jpegs = listOf(TestImages.jpegHeader(30, 40), TestImages.jpegHeader(50, 20))
        val (job, _) = complete("job-jpeg", "source", "manga", "ch1", pages = jpegs, extension = "jpg")
        val id = service.chapters(owner, entry.libraryId).single().id
        val before = service.pages(owner, id)
        assertEquals(formula(job.id, jpegs, "image/jpeg"), before.version)

        save(rule(ImageEncoding.Jpeg(90)))
        assertEquals(pageList(before), pageList(service.pages(owner, id)))
        service.image(owner, id, before.pages[1].id).use {
            assertEquals("image/jpeg", it.contentType)
            assertArrayEquals(jpegs[1], it.input.readAllBytes())
        }
        assertTrue(engine.renders.isEmpty())
    }

    @Test
    fun `a WebP to JPEG rule lists and serves JPEG pages under a new version, and pages of the previous list are stale`() {
        val engine = FakeImageEngine()
        converting(engine)
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("ch1" to "1")))
        val webps = listOf(TestImages.webpHeader(30, 40), TestImages.webpHeader(50, 20))
        val (job, _) = complete("job-webp", "source", "manga", "ch1", cbz = true, pages = webps, extension = "webp")
        val id = service.chapters(owner, entry.libraryId).single().id
        val before = service.pages(owner, id)
        assertEquals(listOf("image/webp", "image/webp"), before.pages.map { it.contentType })

        save(rule(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP)))
        val after = service.pages(owner, id)
        assertEquals(id, after.chapterId)
        assertNotEquals(before.version, after.version)
        assertEquals(formula(job.id, webps, "image/webp", listOf("jpeg90", "jpeg90")), after.version)
        assertEquals(listOf("image/jpeg", "image/jpeg"), after.pages.map { it.contentType })
        assertEquals(listOf(30 to 40, 50 to 20), after.pages.map { it.width to it.height })
        assertTrue(engine.renders.isEmpty(), "the list is announced without converting")

        service.image(owner, id, after.pages[0].id).use {
            assertEquals("image/jpeg", it.contentType)
            assertEquals("jpeg90", it.encodingToken)
            val bytes = it.input.readAllBytes()
            assertEquals(it.contentLength, bytes.size.toLong())
            assertArrayEquals(TestImages.jpegHeader(30, 40), bytes)
        }
        assertEquals(1, engine.renders.size)
        assertEquals(ReadingApiFailure.STALE_PAGE, failure { service.image(owner, id, before.pages[0].id) })
        assertEquals(emptyList<Path>(), Files.list(conversions).use { it.toList() }, "no conversion file is left")

        // Back without rules: the version from before, and the converted list's links are stale.
        save()
        assertEquals(pageList(before), pageList(service.pages(owner, id)))
        assertEquals(ReadingApiFailure.STALE_PAGE, failure { service.image(owner, id, after.pages[0].id) })
    }

    @Test
    fun `a page whose conversion fails is served as stored, with its real type, under the same version`() {
        val engine = FakeImageEngine(beforeRender = { _, _ -> throw ImageEngineFailure(ImageEngineFailure.FAILED) })
        converting(engine)
        open()
        val entry = library.add(snapshot("source", "manga", "Work", listOf("ch1" to "1")))
        val webps = listOf(TestImages.webpHeader(30, 40), TestImages.webpHeader(50, 20))
        complete("job-failing", "source", "manga", "ch1", pages = webps, extension = "webp")
        val id = service.chapters(owner, entry.libraryId).single().id
        save(rule(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP)))
        val listed = service.pages(owner, id)
        assertEquals("image/jpeg", listed.pages[0].contentType)

        service.image(owner, id, listed.pages[0].id).use {
            assertEquals("image/webp", it.contentType)
            assertEquals("", it.encodingToken)
            assertArrayEquals(webps[0], it.input.readAllBytes())
        }
        assertEquals(1, engine.renders.size)
        assertEquals(pageList(listed), pageList(service.pages(owner, id)))
        assertEquals(emptyList<Path>(), Files.list(conversions).use { it.toList() }, "no conversion file is left")
    }

    private fun PersistenceFixture.bind(
        libraryId: String,
        sourceId: String?,
        mangaId: String?,
    ) = persistence.db.write {
        val changed =
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq libraryId }) {
                it[ServerLibraryEntriesTable.sourceId] = sourceId
                it[ServerLibraryEntriesTable.mangaId] = mangaId
            }
        check(changed == 1)
    }
}
