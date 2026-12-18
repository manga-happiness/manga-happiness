package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ChapterImportFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImportSessionView
import app.mangahappiness.application.services.ChapterImportService
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.imports.AssignmentOrigin
import app.mangahappiness.domain.models.imports.ImportOutcome
import app.mangahappiness.domain.models.imports.ImportSessionState
import app.mangahappiness.domain.models.imports.SuggestionLayer
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.services.ChapterImportBusinessService.Blocker
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.storage.ChapterImportFixture.Companion.png
import app.mangahappiness.infrastructure.storage.ChapterImportFixture.Companion.sha256
import app.mangahappiness.infrastructure.storage.ChapterImportFixture.Companion.tree
import app.mangahappiness.infrastructure.storage.ChapterImportFixture.Companion.zip
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

@WithPersistence
class ChapterImportTest {
    @TempDir lateinit var directory: Path
    private val fixture by lazy { ChapterImportFixture(directory, ImportArchiveLimits(maxEntries = 8)) }

    /** A library work listing chapters 1 to 50, plus a repost of chapter 3 under another ID. */
    private val work by lazy {
        fixture.work(
            "Solo Leveling",
            "manga",
            (50 downTo 1).map { fixture.chapter("c$it", "$it") } + fixture.chapter("c3-repost", "3", "Capítulo 3 (repost)"),
        )
    }

    private fun ChapterImportService.upload(
        owner: String,
        session: String,
        vararg files: Pair<String, ByteArray>,
    ) = files.forEach { (path, bytes) -> upload(owner, session, path, bytes.size.toLong(), ByteArrayInputStream(bytes)) }

    private fun ImportSessionView.item(path: String) = items.single { it.path == path }

    /** Starts a session for [owner], uploads [files] and analyzes them. */
    private fun reviewed(
        service: ChapterImportService,
        owner: String,
        vararg files: Pair<String, ByteArray>,
    ): ImportSessionView {
        val session = service.start(owner).session.id
        service.upload(owner, session, *files)
        val analyzed = service.analyze(owner, session)
        assertEquals(ImportSessionState.REVIEW, service.session(owner, session).session.state, analyzed.toString())
        return service.session(owner, session)
    }

    @Test
    fun `a CBZ exported by another installation is assigned by its manifest, imported and read like a download`() {
        work
        val service = fixture.service()
        val owner = fixture.user("curator")
        val view = reviewed(service, owner, "chapter-Capitulo 5-other.cbz" to fixture.platformCbz("source", "manga", "c5", "5"))
        val item = view.items.single()
        assertEquals(SuggestionLayer.MANIFEST, item.suggestionLayer)
        assertEquals(AssignmentOrigin.MANIFEST, item.assignment?.origin)
        assertEquals("c5", item.assignment?.chapterId)
        assertTrue(item.marked)
        assertTrue(view.blockers.isEmpty())

        val done = service.confirm(owner, view.session.id, replace = false)
        assertEquals(ImportSessionState.DONE, service.session(owner, done.session.id).session.state)
        val result =
            checkNotNull(
                service
                    .session(owner, view.session.id)
                    .items
                    .single()
                    .result,
            )
        assertEquals(ImportOutcome.IMPORTED, result.outcome)
        // A downloaded chapter of origin IMPORTED, and no download job.
        val downloaded = checkNotNull(fixture.repository.downloaded(checkNotNull(result.jobId)))
        assertEquals(DownloadOrigin.IMPORTED, downloaded.origin)
        assertNull(fixture.repository.job(downloaded.id))
        assertTrue(fixture.repository.jobs().isEmpty())
        assertEquals(
            listOf("source", "manga", "c5", "5"),
            listOf(downloaded.sourceId, downloaded.mangaId, downloaded.chapterId, downloaded.chapterNumber),
        )
        assertEquals(work.libraryId, downloaded.libraryId)
        assertEquals(work.chapter("c5")!!.key, downloaded.chapterKey)
        assertEquals(2, downloaded.fileCount)
        // Read from the platform output under the library tree, never from the uploaded file.
        assertNotNull(fixture.reader.images(downloaded))
        assertTrue(downloaded.relativePath.startsWith("library/"))
        ZipFile(fixture.downloads.resolve(downloaded.relativePath).toFile()).use { zip ->
            val manifest = JsonValues.parse(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes().toString(Charsets.UTF_8))
            assertEquals(downloaded.id, scalar(manifest.field("downloadId")))
            assertEquals(downloaded.id, scalar(manifest.field("downloadId")))
            assertEquals("c5", scalar(manifest.field("chapter").field("chapterId")))
        }
        // The upload is gone once the report exists.
        assertTrue(
            fixture.downloads
                .resolve("staging/imports/${view.session.id}")
                .tree()
                .isEmpty(),
        )
    }

    @Test
    fun `a chapter the work no longer lists goes into a local chapter that the source later takes over`() {
        work
        val service = fixture.service()
        val owner = fixture.user("curator")
        val view = reviewed(service, owner, "chapter-99.cbz" to fixture.platformCbz("source", "manga", "c99", "99"))
        val item = view.items.single()
        // The manifest names the work, which has no chapter 99: a local chapter is filled in.
        assertEquals(AssignmentOrigin.MANIFEST, item.assignment?.origin)
        assertNull(item.assignment?.chapterId)
        assertEquals("99", item.assignment?.local?.number)
        assertTrue(view.blockers.isEmpty())
        // The user may change it; a number that is not one is refused.
        service.chooseLocal(owner, view.session.id, item.id, null, "99", "Capítulo extra")
        val invalid =
            assertThrows<ChapterImportFailure> { service.chooseLocal(owner, view.session.id, item.id, null, "noventa", "Capítulo extra") }
        assertEquals(ChapterImportFailure.INVALID_LOCAL_CHAPTER, invalid.code)

        service.confirm(owner, view.session.id, replace = false)
        val result =
            checkNotNull(
                service
                    .session(owner, view.session.id)
                    .items
                    .single()
                    .result,
            )
        assertEquals(ImportOutcome.IMPORTED, result.outcome)
        val downloaded = checkNotNull(fixture.repository.downloaded(checkNotNull(result.jobId)))
        val entry = checkNotNull(fixture.repository.entryById(work.libraryId))
        val local = entry.chapters.single { it.local }
        assertTrue(local.id.startsWith("local-"))
        assertEquals("Capítulo extra", local.chapter.name)
        assertEquals("99", local.chapter.canonicalNumber?.text)
        assertFalse(local.availableAtSource)
        // Placed by its number, newest first, and never offered to the source.
        assertEquals(local.id, entry.chapters.first().id)
        assertTrue(
            entry.sourceSnapshot.details.chapters
                .none { it.reference.id == local.id },
        )
        assertEquals(listOf(local.id, local.key), listOf(downloaded.chapterId, downloaded.chapterKey))
        assertNotNull(fixture.reader.images(downloaded))

        // The source lists chapter 99 again: it takes the local chapter's key, so the download stays with it.
        val listed = entry.sourceSnapshot.details
        val refresh =
            fixture.repository.refreshSnapshot(
                entry.identity,
                entry.membershipRevision,
                CatalogSnapshot(listed.copy(chapters = listOf(fixture.chapter("c99", "99")) + listed.chapters), 20),
                DiscoveryOrigin.MANUAL,
                null,
            )
        assertTrue(refresh.published)
        assertNull(refresh.discovery, "a merged chapter is not new")
        val merged = checkNotNull(fixture.repository.entryById(work.libraryId))
        assertEquals(local.key, merged.chapter("c99")?.key)
        assertEquals("c99", merged.chapter(local.id)?.supersededBy)
        assertEquals(local.key, fixture.repository.downloaded(downloaded.id)?.chapterKey)

        // Its files can go now: the source has the chapter, which stays in the work.
        assertTrue(fixture.repository.delete(downloaded.id, downloaded.relativePath))
        assertNotNull(checkNotNull(fixture.repository.entryById(work.libraryId)).chapter("c99"))
    }

    @Test
    fun `a local chapter leaves the work with its only files`() {
        work
        val service = fixture.service()
        val owner = fixture.user("curator")
        val comicInfo = "<ComicInfo><Number>120</Number><Title>A Carta de Lily</Title></ComicInfo>".toByteArray()
        val view =
            reviewed(service, owner, "Solo Leveling - Cap. 120.cbz" to zip(listOf("ComicInfo.xml" to comicInfo, "1.png" to png(20, 20))))
        val item = view.items.single()
        assertNull(item.assignment)
        service.assign(owner, view.session.id, listOf(item.id), work.libraryId)
        val assigned = service.session(owner, view.session.id).items.single()
        assertEquals("120", assigned.assignment?.local?.number)
        // A CBZ is named by its ComicInfo title, never by its file name.
        assertEquals("A Carta de Lily", assigned.assignment?.local?.name)

        service.confirm(owner, view.session.id, replace = false)
        val result =
            checkNotNull(
                service
                    .session(owner, view.session.id)
                    .items
                    .single()
                    .result,
            )
        assertEquals(ImportOutcome.IMPORTED, result.outcome)
        val downloaded = checkNotNull(fixture.repository.downloaded(checkNotNull(result.jobId)))
        assertTrue(checkNotNull(fixture.repository.entryById(work.libraryId)).chapters.any { it.local })

        assertTrue(fixture.repository.delete(downloaded.id, downloaded.relativePath))
        assertTrue(checkNotNull(fixture.repository.entryById(work.libraryId)).chapters.none { it.local })
    }

    @Test
    fun `a CBZ with PNG pages imported with a WebP conversion is saved as WebP`() {
        work
        fixture.repository.saveSettings(DownloadSettings(splitTallImages = false, imageEncoding = ImageEncoding.Webp(90)))
        val service = fixture.service()
        val owner = fixture.user("curator")
        val view = reviewed(service, owner, "chapter-5.cbz" to fixture.platformCbz("source", "manga", "c5", "5"))
        service.confirm(owner, view.session.id, replace = false)
        val result =
            checkNotNull(
                service
                    .session(owner, view.session.id)
                    .items
                    .single()
                    .result,
            )
        assertEquals(ImportOutcome.IMPORTED, result.outcome)
        val downloaded = checkNotNull(fixture.repository.downloaded(checkNotNull(result.jobId)))
        assertEquals(listOf("image/webp", "image/webp"), checkNotNull(fixture.reader.images(downloaded)).map { it.contentType })
        ZipFile(fixture.downloads.resolve(downloaded.relativePath).toFile()).use { zip ->
            val names =
                zip
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .toList()
            assertEquals(listOf("000001__000001.webp", "000002__000001.webp", "ComicInfo.xml", "manifest.json"), names)
            assertTrue(
                names.take(2).all {
                    ImageHeaders.detect(zip.getInputStream(zip.getEntry(it)).use { input -> input.readAllBytes() }) ==
                        "webp"
                },
            )
        }
    }

    @Test
    fun `an import whose conversion fails is imported unconverted with the WARN line in the log`() {
        val log = RecordingWorkLog()
        val failing =
            ChapterImportFixture(
                Files.createDirectories(directory.resolve("failing")),
                engine = FakeImageEngine(beforeRender = { _, _ -> throw ImageEngineFailure(ImageEngineFailure.FAILED) }),
                log = log,
            )
        failing.work("Solo Leveling", "manga", listOf(failing.chapter("c5", "5")))
        failing.repository.saveSettings(DownloadSettings(splitTallImages = false, imageEncoding = ImageEncoding.Webp(90)))
        val service = failing.service()
        val owner = failing.user("curator")
        val session = service.start(owner).session.id
        service.upload(owner, session, "chapter-5.cbz" to failing.platformCbz("source", "manga", "c5", "5"))
        service.analyze(owner, session)
        service.confirm(owner, session, replace = false)
        val result =
            checkNotNull(
                service
                    .session(owner, session)
                    .items
                    .single()
                    .result,
            )
        assertEquals(ImportOutcome.IMPORTED, result.outcome)
        val downloaded = checkNotNull(failing.repository.downloaded(checkNotNull(result.jobId)))
        assertEquals(listOf("image/png", "image/png"), checkNotNull(failing.reader.images(downloaded)).map { it.contentType })
        assertEquals(1, log.lines.size)
        assertTrue(
            log.lines.single().startsWith("WARN Image conversion (save): download ${downloaded.id} "),
            log.lines.single(),
        )
        assertTrue(log.lines.single().endsWith("to WEBP failed and was saved unconverted, code IMAGE_ENGINE_FAILED"))
    }

    @Test
    fun `a manifest naming a chapter the source reposted imports into the version listed now`() {
        work
        // The source moved chapter 5 to another ID: the old ID stays in the list as a previous version.
        val current = checkNotNull(fixture.repository.entryById(work.libraryId))
        val chapters =
            current.sourceSnapshot.details.chapters
                .map { if (it.reference.id == "c5") fixture.chapter("c5-new", "5") else it }
        fixture.repository.refreshSnapshot(
            current.identity,
            current.membershipRevision,
            current.snapshot.copy(details = current.snapshot.details.copy(chapters = chapters), obtainedAt = 20, chaptersObtainedAt = 20),
        )
        assertEquals(
            "c5-new",
            fixture.repository
                .entryById(work.libraryId)!!
                .chapter("c5")
                ?.supersededBy,
        )
        val service = fixture.service()
        val owner = fixture.user("curator")
        val view = reviewed(service, owner, "chapter-Capitulo 5-old.cbz" to fixture.platformCbz("source", "manga", "c5", "5"))
        val item = view.items.single()
        assertEquals(AssignmentOrigin.MANIFEST, item.assignment?.origin)
        assertEquals("c5-new", item.assignment?.chapterId)
        assertEquals(false, view.chapters.getValue(item.id).previousVersion)
        assertTrue(service.chapters(work.libraryId).single { it.id == "c5" }.previousVersion)

        service.confirm(owner, view.session.id, replace = false)
        val job =
            fixture.repository.downloaded(
                checkNotNull(
                    service
                        .session(owner, view.session.id)
                        .items
                        .single()
                        .result
                        ?.jobId,
                ),
            )!!
        assertEquals("c5-new", job.chapterId)
        // Imported into the chapter key, so the chapter listed now counts as downloaded.
        assertEquals(
            fixture.repository
                .entryById(work.libraryId)!!
                .chapter("c5-new")
                ?.key,
            job.chapterKey,
        )
    }

    @Test
    fun `a manifest with a chapter key of this installation imports into the current version of that key`() {
        work
        val key = checkNotNull(checkNotNull(fixture.repository.entryById(work.libraryId)).chapter("c5")?.key)
        val service = fixture.service()
        val owner = fixture.user("curator")
        // Written under a chapter ID the work no longer lists, as a backup made before the source changed IDs.
        val ours = fixture.platformCbz("source", "manga", "obra/cap-5", "5", key = key)
        val view = reviewed(service, owner, "chapter-5-ours.cbz" to ours)
        val item = view.items.single()
        assertEquals(AssignmentOrigin.MANIFEST, item.assignment?.origin)
        assertEquals("c5", item.assignment?.chapterId)
        assertEquals(key, item.detection.identity?.key)
        assertEquals(
            key,
            fixture.store
                .items(view.session.id)
                .single()
                .detection.identity
                ?.key,
        )

        service.confirm(owner, view.session.id, replace = false)
        val jobId =
            checkNotNull(
                service
                    .session(owner, view.session.id)
                    .items
                    .single()
                    .result
                    ?.jobId,
            )
        val job = checkNotNull(fixture.repository.downloaded(jobId))
        assertEquals("c5", job.chapterId)
        assertEquals(key, job.chapterKey)
    }

    @Test
    fun `a manifest of another installation is assigned by its chapter ID, its unknown key never decides`() {
        work
        val service = fixture.service()
        val owner = fixture.user("curator")
        val foreign = "00000000-0000-4000-8000-0000000000ff"
        val known = fixture.platformCbz("source", "manga", "c5", "5", key = foreign)
        val unknown = fixture.platformCbz("source", "manga", "never-listed", "5", key = foreign)
        val view = reviewed(service, owner, "chapter-5-known.cbz" to known, "chapter-5-unknown.cbz" to unknown)
        val byPath = view.items.associateBy { it.path }
        assertEquals("c5", byPath.getValue("chapter-5-known.cbz").assignment?.chapterId)
        assertEquals(AssignmentOrigin.MANIFEST, byPath.getValue("chapter-5-known.cbz").assignment?.origin)
        assertEquals(null, byPath.getValue("chapter-5-unknown.cbz").assignment)
        assertEquals(work.libraryId, byPath.getValue("chapter-5-unknown.cbz").suggestedLibraryId)
    }

    @Test
    fun `images are accepted by their real header, in natural order, split by the global preference`() {
        work
        fixture.repository.saveSettings(DownloadSettings(saveAsCbz = false, splitTallImages = true, splitTargetHeightPx = 100))
        val service = fixture.service()
        val owner = fixture.user("curator")
        val pages = listOf(png(20, 300, 1), png(20, 30, 2), png(20, 30, 10))
        val animated = Files.readAllBytes(Path.of(javaClass.getResource("/images/animated.webp")!!.toURI()))
        val bomb = zip(listOf("001.png" to ByteArray(20 * 1024 * 1024)), level = 9)
        val html = "<html><body>not an image</body></html>".toByteArray()
        // JPEG magic followed by HTML: it passes the header check of the analysis, not the full validation.
        val disguised = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte()) + html
        val view =
            reviewed(
                service,
                owner,
                "Obra/Cap 7/10.png" to pages[2],
                "Obra/Cap 7/2.png" to pages[1],
                "Obra/Cap 7/1.png" to pages[0],
                "Obra/Cap 8/1.webp" to animated,
                "Obra/Cap 9/1.jpg" to html,
                "Obra/Cap 10/1.jpg" to disguised,
                "Cap 11.cbz" to bomb,
                "Cap 12.cbz" to zip(listOf("../evil.png" to pages[1], "001.png" to pages[1])),
                "Cap 13.cbz" to zip(listOf("/abs.png" to pages[1])),
                "Cap 14.cbz" to zip((1..9).map { "$it.png" to pages[1] }),
                "Cap 15.cbz" to zip(listOf("ComicInfo.xml" to "<ComicInfo/>".toByteArray())),
            )
        assertEquals("INVALID_IMAGE_BYTES", view.item("Obra/Cap 9").invalidReason)
        assertEquals("ARCHIVE_COMPRESSION_RATIO", view.item("Cap 11.cbz").invalidReason)
        assertEquals("ARCHIVE_UNSAFE_ENTRY", view.item("Cap 12.cbz").invalidReason)
        assertEquals("ARCHIVE_UNSAFE_ENTRY", view.item("Cap 13.cbz").invalidReason)
        assertEquals("ARCHIVE_TOO_MANY_ENTRIES", view.item("Cap 14.cbz").invalidReason)
        assertEquals("NO_IMAGES", view.item("Cap 15.cbz").invalidReason)
        val invalid = view.items.filter { !it.valid }
        assertTrue(invalid.none { it.marked })
        assertEquals(
            ChapterImportFailure.ITEM_INVALID,
            assertThrows<ChapterImportFailure> { service.mark(owner, view.session.id, listOf(invalid.first().id), true) }.code,
        )
        val valid = view.items.filter { it.valid }.map { it.id }
        val assigned = service.assign(owner, view.session.id, valid, work.libraryId)
        assertEquals(
            listOf("c7", "c8", "c10"),
            listOf("Obra/Cap 7", "Obra/Cap 8", "Obra/Cap 10").map { assigned.item(it).assignment?.chapterId },
        )
        service.confirm(owner, view.session.id, replace = false)
        val report = service.session(owner, view.session.id).items.associate { it.path to it.result }

        val natural = fixture.repository.downloaded(checkNotNull(report.getValue("Obra/Cap 7")?.jobId))!!
        // The pages were taken in natural order (1, 2, 10), as the manifest's source checksums record.
        val output = fixture.downloads.resolve(natural.relativePath)
        val manifest =
            if (natural.cbz) {
                ZipFile(output.toFile()).use { zip ->
                    JsonValues.parse(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes().toString(Charsets.UTF_8))
                }
            } else {
                JsonValues.parse(Files.readString(output.resolve("manifest.json")))
            }
        assertEquals(
            listOf(sha256(pages[0]), sha256(pages[1]), sha256(pages[2])),
            manifest.field("sourceChecksums").elements().map(::scalar),
        )
        // The tall first page was split into parts of at most 100 pixels; the others were kept.
        val images = checkNotNull(fixture.reader.images(natural))
        assertEquals(listOf(0, 0, 0, 1, 2), images.map { it.sourcePage })
        val still = fixture.repository.downloaded(checkNotNull(report.getValue("Obra/Cap 8")?.jobId))!!
        assertEquals(1, still.fileCount, "an animated image is preserved, never split")

        assertEquals(ImportOutcome.FAILED, report.getValue("Obra/Cap 10")?.outcome)
        assertEquals("INVALID_IMAGE_BYTES", report.getValue("Obra/Cap 10")?.reason)
        assertEquals(ImportOutcome.INVALID, report.getValue("Obra/Cap 9")?.outcome)
        assertEquals("ARCHIVE_UNSAFE_ENTRY", report.getValue("Cap 12.cbz")?.reason)
        // Nothing partial was promoted for the failed item and nothing escaped the staging folder.
        assertEquals(2, fixture.repository.all().count { it.origin == DownloadOrigin.IMPORTED })
        assertTrue(fixture.repository.jobs().isEmpty())
        val library = fixture.downloads.resolve("library").tree()
        assertTrue(library.none { it.contains("Capítulo 10") || it.endsWith(".part") }, library.toString())
        assertTrue(directory.tree().none { it.endsWith("evil.png") || it.endsWith("abs.png") })
    }

    @Test
    fun `existing downloads of the same number are skipped by default and replaced only on request`() {
        val existing = fixture.download(work, work.chapter("c3")!!.chapter)
        val service = fixture.service()
        val owner = fixture.user("curator")
        val chapter = png(20, 25, 33)

        // Unchecked: the chapter itself, and another chapter of the same canonical number, are skipped.
        var view = reviewed(service, owner, "Solo/Cap 3/1.png" to chapter)
        service.assign(owner, view.session.id, view.items.map { it.id }, work.libraryId)
        assertTrue(
            service
                .session(owner, view.session.id)
                .chapters.values
                .single()
                .downloaded,
        )
        service.confirm(owner, view.session.id, replace = false)
        assertEquals(
            ImportOutcome.SKIPPED,
            service
                .session(owner, view.session.id)
                .items
                .single()
                .result
                ?.outcome,
        )
        assertEquals(
            "ALREADY_DOWNLOADED",
            service
                .session(owner, view.session.id)
                .items
                .single()
                .result
                ?.reason,
        )
        view = reviewed(service, owner, "Solo/Cap 3/1.png" to chapter)
        service.chooseChapter(owner, view.session.id, view.items.single().id, work.libraryId, "c3-repost")
        service.confirm(owner, view.session.id, replace = false)
        assertEquals(
            "ALREADY_DOWNLOADED",
            service
                .session(owner, view.session.id)
                .items
                .single()
                .result
                ?.reason,
        )
        assertNotNull(fixture.repository.downloaded(existing.id))

        // Checked, but the new output fails: the previous download stays intact.
        val disguised = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte()) + "<html>".toByteArray()
        view = reviewed(service, owner, "Solo/Cap 3/1.jpg" to disguised)
        service.assign(owner, view.session.id, view.items.map { it.id }, work.libraryId)
        service.confirm(owner, view.session.id, replace = true)
        assertEquals(
            ImportOutcome.FAILED,
            service
                .session(owner, view.session.id)
                .items
                .single()
                .result
                ?.outcome,
        )
        assertNotNull(fixture.reader.images(fixture.repository.downloaded(existing.id)!!))

        // Checked and valid: the new output is read and the previous one is replaced and deleted.
        view = reviewed(service, owner, "Solo/Cap 3/1.png" to chapter)
        service.assign(owner, view.session.id, view.items.map { it.id }, work.libraryId)
        service.confirm(owner, view.session.id, replace = true)
        val result =
            checkNotNull(
                service
                    .session(owner, view.session.id)
                    .items
                    .single()
                    .result,
            )
        assertEquals(ImportOutcome.IMPORTED, result.outcome)
        assertEquals(ChapterImportService.REPLACED, result.reason)
        val previous =
            fixture.downloads
                .resolve("library")
                .tree()
                .single { it.contains(existing.id) }
        assertNull(fixture.repository.downloaded(existing.id))
        // The job that downloaded it stays in the history; its files go once the removal runs.
        assertNotNull(fixture.repository.job(existing.id))
        fixture.removals.run()
        assertTrue(
            fixture.downloads
                .resolve("library")
                .tree()
                .none { it.contains(existing.id) },
            previous,
        )
        assertNotNull(fixture.reader.images(fixture.repository.downloaded(result.jobId!!)!!))
    }

    @Test
    fun `the analysis suggests by ComicInfo, Mihon layout and name without assigning, and matches chapters by number`() {
        work
        fixture.work("Outra Obra", "other", listOf(fixture.chapter("o1", "1", mangaId = "other")))
        val service = fixture.service()
        val owner = fixture.user("curator")
        val page = png(20, 20, 4)
        val comic = """<?xml version="1.0"?><ComicInfo><Series>SOLO leveling</Series><Number>9</Number></ComicInfo>""".toByteArray()
        val view =
            reviewed(
                service,
                owner,
                "comic.cbz" to zip(listOf("ComicInfo.xml" to comic, "01.png" to page)),
                "Mangá Fonte (PT-BR)/Solo Leveling/Equipe X_Capítulo 10/001.png" to page,
                "Cap. 45.cbz" to zip(listOf("1.png" to page)),
                "Cap. 99.cbz" to zip(listOf("1.png" to page)),
                "extras.cbz" to zip(listOf("1.png" to page)),
                "outside.cbz" to fixture.platformCbz("source", "not-in-library", "x1", "1"),
            )
        val comicItem = view.item("comic.cbz")
        assertEquals(work.libraryId, comicItem.suggestedLibraryId)
        assertEquals(SuggestionLayer.COMIC_INFO, comicItem.suggestionLayer)
        assertEquals("9", view.numbers[comicItem.id])
        val mihon = view.item("Mangá Fonte (PT-BR)/Solo Leveling/Equipe X_Capítulo 10")
        assertEquals(work.libraryId, mihon.suggestedLibraryId)
        assertEquals(SuggestionLayer.MIHON, mihon.suggestionLayer)
        assertEquals("10", view.numbers[mihon.id])
        assertEquals(SuggestionLayer.NAME, view.item("Cap. 45.cbz").suggestionLayer)
        assertNull(view.item("Cap. 45.cbz").suggestedLibraryId)
        assertNull(view.item("extras.cbz").suggestionLayer)
        assertEquals(SuggestionLayer.MANIFEST, view.item("outside.cbz").suggestionLayer)
        assertNull(view.item("outside.cbz").suggestedLibraryId)
        // Suggestions never assign by themselves: everything is pending.
        assertTrue(view.items.all { it.assignment == null })
        assertEquals(setOf(Blocker.PENDING_ITEMS), view.blockers)

        val accepted = service.acceptSuggestions(owner, view.session.id, listOf(comicItem.id, mihon.id))
        assertEquals("c9", accepted.item("comic.cbz").assignment?.chapterId)
        assertEquals("c10", accepted.item(mihon.path).assignment?.chapterId)
        assertEquals(AssignmentOrigin.USER, accepted.item(mihon.path).assignment?.origin)
        val batch = listOf("Cap. 45.cbz", "Cap. 99.cbz", "extras.cbz").map { view.item(it).id }
        val assigned = service.assign(owner, view.session.id, batch, work.libraryId)
        assertEquals("c45", assigned.item("Cap. 45.cbz").assignment?.chapterId)
        assertNull(assigned.item("Cap. 99.cbz").assignment?.chapterId, "a number the list does not have stays pending")
        assertNull(assigned.item("extras.cbz").assignment?.chapterId)
        assertEquals(
            ChapterImportFailure.NOT_CONFIRMABLE,
            assertThrows<ChapterImportFailure> { service.confirm(owner, view.session.id, replace = false) }.code,
        )
        service.chooseChapter(owner, view.session.id, view.item("Cap. 99.cbz").id, null, "c20")
        service.mark(owner, view.session.id, listOf(view.item("extras.cbz").id, view.item("outside.cbz").id), false)

        // Two marked items for the same chapter are a conflict until one changes.
        val conflict = service.chooseChapter(owner, view.session.id, view.item("Cap. 45.cbz").id, null, "c9")
        assertEquals(setOf(comicItem.id, view.item("Cap. 45.cbz").id), conflict.conflicts)
        assertEquals(setOf(Blocker.CONFLICTS), conflict.blockers)
        assertEquals("c9", conflict.chapters.getValue(view.item("Cap. 45.cbz").id).id)
        val solved = service.chooseChapter(owner, view.session.id, view.item("Cap. 45.cbz").id, null, "c45")
        assertTrue(solved.blockers.isEmpty())

        service.confirm(owner, view.session.id, replace = false)
        val report = service.session(owner, view.session.id).items.associate { it.path to it.result }
        assertEquals(ImportOutcome.IMPORTED, report.getValue("Cap. 99.cbz")?.outcome)
        assertEquals("c20", fixture.repository.downloaded(report.getValue("Cap. 99.cbz")!!.jobId!!)!!.chapterId)
        assertEquals(ImportOutcome.SKIPPED, report.getValue("extras.cbz")?.outcome)
        assertEquals(ChapterImportService.NOT_SELECTED, report.getValue("extras.cbz")?.reason)
        assertEquals(4, report.values.count { it?.outcome == ImportOutcome.IMPORTED })
    }

    @Test
    fun `processor metadata round trips from archive and folder and is regenerated for the destination`() {
        val source =
            fixture.work(
                "Aventura & Segredos",
                "original",
                listOf(fixture.chapter("c8", "8", mangaId = "original"), fixture.chapter("c7", "7", mangaId = "original")),
                "ongoing",
            )
        val destination = fixture.work("Destino", "destination", listOf(fixture.chapter("c8", "8", mangaId = "destination")))
        val service = fixture.service()
        val owner = fixture.user("curator")
        val inputs = mutableListOf<Pair<String, ByteArray>>()
        for (cbz in listOf(true, false)) {
            fixture.repository.saveSettings(DownloadSettings(saveAsCbz = cbz))
            val chapterId = if (cbz) "c7" else "c8"
            val originalChapter =
                source.snapshot.details.chapters
                    .single { it.reference.id == chapterId }
            val job = fixture.download(source, originalChapter)
            val downloaded = checkNotNull(fixture.repository.downloaded(job.id))
            val path = fixture.downloads.resolve(downloaded.relativePath)
            if (cbz) {
                val entries =
                    ZipFile(path.toFile()).use { archive ->
                        archive
                            .entries()
                            .asSequence()
                            .map {
                                it.name to
                                    archive.getInputStream(it).use { stream ->
                                        stream.readAllBytes()
                                    }
                            }.toList()
                    }
                assertTrue(
                    entries
                        .single { it.first == "ComicInfo.xml" }
                        .second
                        .decodeToString()
                        .contains("ty:PublishingStatusTachiyomi"),
                )
                inputs += "original.cbz" to Files.readAllBytes(path)
                inputs += "metadata.cbz" to zip(entries.filter { it.first != "manifest.json" })
            } else {
                Files.list(path).use { files ->
                    files.filter { it.fileName.toString() != "manifest.json" }.forEach {
                        inputs += "folder/${it.fileName}" to Files.readAllBytes(it)
                    }
                }
            }
        }
        val view = reviewed(service, owner, *inputs.toTypedArray())
        for ((path, number) in listOf("metadata.cbz" to "7", "folder" to "8")) {
            val item = view.item(path)
            assertEquals(source.libraryId, item.suggestedLibraryId)
            assertEquals(SuggestionLayer.COMIC_INFO, item.suggestionLayer)
            assertEquals(number, view.numbers[item.id])
            assertNull(item.assignment)
        }
        assertEquals(SuggestionLayer.MANIFEST, view.item("original.cbz").suggestionLayer)
        assertEquals("c7", view.item("original.cbz").assignment?.chapterId)

        val installations = fixture.database.bean<app.mangahappiness.application.stores.SourceInstallationStore>()
        val installed = checkNotNull(installations.installation("source"))
        assertTrue(installations.removeInstallation(installed.sourceId, installed.revision))
        val chosen = view.item("metadata.cbz")
        service.chooseChapter(owner, view.session.id, chosen.id, destination.libraryId, "c8")
        service.mark(owner, view.session.id, view.items.filter { it.id != chosen.id }.map { it.id }, false)
        service.confirm(owner, view.session.id, replace = false)
        val result = checkNotNull(service.session(owner, view.session.id).item(chosen.path).result)
        assertEquals(ImportOutcome.IMPORTED, result.outcome)
        val imported = checkNotNull(fixture.repository.downloaded(checkNotNull(result.jobId)))
        assertEquals(2, fixture.reader.images(imported)?.size)
        val xml = Files.readString(fixture.downloads.resolve(imported.relativePath).resolve("ComicInfo.xml"))
        assertTrue(xml.contains("<Series>Destino</Series>"))
        assertTrue(xml.contains("<Number>8</Number>"))
        assertTrue(xml.contains("<PageCount>2</PageCount>"))
        assertFalse(xml.contains("PublishingStatusTachiyomi"))
        assertFalse(xml.contains("<LanguageISO>"))
    }

    @Test
    fun `drafts resume after a restart, stay isolated, are discarded and expire with their files`() {
        work
        val owner = fixture.user("curator")
        val other = fixture.user("admin", app.mangahappiness.domain.models.user.UserRole.ADMIN)
        val first = fixture.service()
        val view = reviewed(first, owner, "Cap. 45.cbz" to zip(listOf("1.png" to png(20, 20))))
        first.assign(owner, view.session.id, view.items.map { it.id }, work.libraryId)
        // Another draft can start next to the one in review.
        val second = first.start(owner).session.id
        assertEquals(listOf(second, view.session.id), first.drafts(owner).drafts.map { it.session.id })

        // A new service over the same volume (a restart) opens the review with the choices made.
        val restarted = fixture.service()
        val resumed = restarted.session(owner, view.session.id)
        assertEquals(ImportSessionState.REVIEW, resumed.session.state)
        assertEquals(
            "c45",
            resumed.items
                .single()
                .assignment
                ?.chapterId,
        )

        // Another user neither sees nor reaches it, and discarding their own draft leaves it alone.
        assertTrue(restarted.drafts(other).drafts.isEmpty())
        assertEquals(
            ChapterImportFailure.SESSION_NOT_FOUND,
            assertThrows<ChapterImportFailure> { restarted.session(other, view.session.id) }.code,
        )
        val theirs = restarted.start(other).session.id
        restarted.upload(other, theirs, "Cap. 45.cbz" to zip(listOf("1.png" to png(20, 20))))
        val uploads = fixture.downloads.resolve("staging/imports")
        restarted.discard(other, theirs)
        assertTrue(uploads.resolve(theirs).tree().isEmpty())
        assertEquals(listOf("upload/Cap. 45.cbz"), uploads.resolve(view.session.id).tree())
        assertEquals(0, fixture.repository.jobs().size)

        // Without activity past the expiry the drafts and their files go; stray folders go too.
        val stray = Files.createDirectories(uploads.resolve("00000000-0000-0000-0000-000000000000/upload"))
        Files.write(stray.resolve("x.cbz"), byteArrayOf(1))
        fixture.clock += fixture.limits.expiryMillis - 1
        assertEquals(0, restarted.expire())
        assertFalse(Files.exists(stray))
        fixture.clock += 2
        assertEquals(2, restarted.expire())
        assertTrue(restarted.drafts(owner).drafts.isEmpty())
        assertFalse(Files.exists(uploads.resolve(view.session.id)))
    }

    @Test
    fun `an interrupted analysis or confirmation continues after a restart without an output lacking its job`() {
        work
        val owner = fixture.user("curator")
        val service = fixture.service()
        val view = reviewed(service, owner, "Cap. 45.cbz" to zip(listOf("1.png" to png(20, 20))))
        service.assign(owner, view.session.id, view.items.map { it.id }, work.libraryId)
        // The process died after promoting an output for job "orphan" and before recording it.
        val item = fixture.store.items(view.session.id).single()
        val entry = checkNotNull(fixture.repository.entryById(work.libraryId))
        val orphanJob =
            app.mangahappiness.domain.models.download.DownloadJob(
                "orphan-job",
                "source",
                "manga",
                "c45",
                "Solo Leveling",
                "Capítulo 45",
                entry.chapter("c45")!!.chapter.reference,
                fixture.repository.settings().outputOptions(),
                createdAt = 1,
                updatedAt = 1,
                chapterNumber = "45",
            )
        val orphan =
            fixture.port.adopt(
                orphanJob,
                view.session.id,
                app.mangahappiness.application.models
                    .StagedImportItem(item.path, item.kind, item.bytes),
            )
        assertTrue(Files.exists(fixture.downloads.resolve(orphan.output.path)))
        val session = checkNotNull(fixture.store.session(view.session.id))
        assertTrue(fixture.store.update(session.copy(state = ImportSessionState.APPLYING)))
        fixture.store.updateItems(listOf(item.copy(adoptionJobId = "orphan-job")))

        fixture.service().recover()
        val result =
            checkNotNull(
                fixture.store
                    .items(view.session.id)
                    .single()
                    .result,
            )
        assertEquals(ImportOutcome.IMPORTED, result.outcome)
        assertFalse(Files.exists(fixture.downloads.resolve(orphan.output.path)), "the output without a record was removed")
        assertNull(fixture.repository.downloaded("orphan-job"))
        assertEquals(1, fixture.repository.all().size)
        assertTrue(fixture.repository.jobs().isEmpty())
        assertEquals(ImportSessionState.DONE, fixture.store.session(view.session.id)!!.state)

        // An analysis the restart interrupted runs again.
        val second = service.start(owner).session.id
        service.upload(owner, second, "Cap. 46.cbz" to zip(listOf("1.png" to png(20, 20))))
        val uploading = checkNotNull(fixture.store.session(second))
        assertTrue(fixture.store.update(uploading.copy(state = ImportSessionState.ANALYZING)))
        fixture.service().recover()
        assertEquals(ImportSessionState.REVIEW, fixture.store.session(second)!!.state)
        assertEquals(1, fixture.store.items(second).size)
    }

    @Test
    fun `a confirmation interrupted after its downloaded chapter was registered keeps that output`() {
        work
        val owner = fixture.user("curator")
        val service = fixture.service()
        val view = reviewed(service, owner, "Cap. 45.cbz" to zip(listOf("1.png" to png(20, 20))))
        service.assign(owner, view.session.id, view.items.map { it.id }, work.libraryId)
        // The process died after registering the downloaded chapter and before writing the item's result.
        val item = fixture.store.items(view.session.id).single()
        val entry = checkNotNull(fixture.repository.entryById(work.libraryId))
        val outcome =
            fixture.adoption.adopt(
                entry,
                checkNotNull(entry.chapter("c45")),
                view.session.id,
                app.mangahappiness.application.models
                    .StagedImportItem(item.path, item.kind, item.bytes),
                "registered-id",
                replace = false,
            )
        val registered = (outcome as app.mangahappiness.application.models.AdoptionOutcome.Imported).downloaded
        val session = checkNotNull(fixture.store.session(view.session.id))
        assertTrue(fixture.store.update(session.copy(state = ImportSessionState.APPLYING)))
        fixture.store.updateItems(listOf(item.copy(adoptionJobId = "registered-id")))

        fixture.service().recover()
        val result =
            checkNotNull(
                fixture.store
                    .items(view.session.id)
                    .single()
                    .result,
            )
        assertEquals(ImportOutcome.IMPORTED, result.outcome)
        assertEquals("registered-id", result.jobId)
        assertTrue(Files.exists(fixture.downloads.resolve(registered.relativePath)), "a registered output is never discarded")
        assertNotNull(fixture.reader.images(checkNotNull(fixture.repository.downloaded("registered-id"))))
    }

    @Test
    fun `file names are stored reversibly and listed exactly as they were sent`() {
        val service = fixture.service()
        val owner = fixture.user("curator")
        val session = service.start(owner).session.id
        val kept = "UHU_#1200 - Capítulo 200_ “A Carta”_1ca5u1.cbz"
        val sent =
            mapOf(
                kept to kept,
                "a<b>:c?.cbz" to "a%3Cb%3E%3Ac%3F.cbz",
                "a:b.cbz" to "a%3Ab.cbz",
                "a?b.cbz" to "a%3Fb.cbz",
                "con.cbz" to "%63on.cbz",
                "a\\b.cbz" to "a%5Cb.cbz",
                "C:/x.cbz" to "C%3A/x.cbz",
                " lead. /tail. .cbz" to " lead.%20/tail. .cbz",
                "Cap\u202e1.cbz" to "Cap\u202e1.cbz",
                "50%.cbz" to "50%25.cbz",
                "Cap:1/1.png" to "Cap%3A1/1.png",
                "Cap?1/1.png" to "Cap%3F1/1.png",
            )
        for (path in sent.keys) service.upload(owner, session, path, 1, ByteArrayInputStream(ByteArray(1)))
        assertEquals(
            sent.values.sorted(),
            fixture.downloads
                .resolve("staging/imports/$session/upload")
                .tree()
                // Hidden entries are partial writes (and the host's own temporary files), never items.
                .filterNot { it.substringAfterLast('/').startsWith(".") }
                .sorted(),
        )
        // Names that only the encoding tells apart never share a file, and the same path replaces its own.
        assertNotNull(service.upload(owner, session, "a:b.cbz", 3, ByteArrayInputStream(ByteArray(3))).replacedBytes)
        assertEquals(3, Files.size(fixture.downloads.resolve("staging/imports/$session/upload/a%3Ab.cbz")))
        assertEquals(sent.size, service.session(owner, session).session.uploadedFiles)
        // Items are listed, and read back, under the names that were sent.
        val archives = sent.keys.filter { it.endsWith(".cbz") }
        assertEquals(
            (archives + listOf("Cap:1", "Cap?1")).sorted(),
            service
                .analyze(owner, session)
                .items
                .map { it.path }
                .sorted(),
        )
    }

    @Test
    fun `a name the server cannot store is refused as too long`() {
        val service = fixture.service()
        val owner = fixture.user("curator")
        val session = service.start(owner).session.id

        fun send(path: String) = service.upload(owner, session, path, 1, ByteArrayInputStream(ByteArray(1)))
        send("a".repeat(251) + ".cbz")
        for (long in listOf("Capítulo ".repeat(40) + "1.cbz", ":".repeat(90) + ".cbz", "${"p".repeat(256)}/1.png")) {
            val failure = assertThrows<ChapterImportFailure> { send(long) }
            assertEquals(ChapterImportFailure.NAME_TOO_LONG, failure.code, long)
            assertEquals(255L, failure.limit)
        }
    }

    @Test
    fun `the name encoding is reversible and decodes only what it writes`() {
        for (name in listOf("plain.cbz", "a:b?c*.cbz", "tail.", "space ", "con", "COM1.zip", "50%", "“quotes”", "\u0001ctl", "%41")) {
            val encoded = ImportPaths.encode(name)
            assertEquals(name, ImportPaths.decode(encoded), encoded)
        }
        assertEquals("tail%2E", ImportPaths.encode("tail."))
        assertEquals("%2541", ImportPaths.encode("%41"))
        assertEquals("%63on.cbz", ImportPaths.encode("con.cbz"))
        for (foreign in listOf("50%", "a%3ab", "%41", "%2Ea", "%C3", "a%2", "%E2%80")) {
            assertNull(ImportPaths.decode(foreign), foreign)
        }
    }

    @Test
    fun `uploads are limited per file, per session and in count, and unsafe paths are refused`() {
        val limited =
            ChapterImportFixture(
                Files.createDirectories(directory.resolve("limited")),
                limits =
                    app.mangahappiness.application.models
                        .ImportLimits(maxFileBytes = 100, maxSessionBytes = 150, maxFiles = 2),
            )
        val service = limited.service()
        val owner = limited.user("curator")
        val session = service.start(owner).session.id

        fun failure(
            path: String,
            bytes: Int,
            declared: Boolean = true,
        ) = assertThrows<ChapterImportFailure> {
            service.upload(owner, session, path, if (declared) bytes.toLong() else null, ByteArrayInputStream(ByteArray(bytes)))
        }
        assertEquals(ChapterImportFailure.FILE_TOO_LARGE, failure("a.cbz", 101).code)
        assertEquals(100L, failure("a.cbz", 101, declared = false).limit)
        for (unsafe in listOf("../a.cbz", "/a.cbz", "a/../b.cbz", "a/./b.cbz", "a//b.cbz", "a/", "loose.png")) {
            assertEquals(ChapterImportFailure.INVALID_PATH, failure(unsafe, 1).code, unsafe)
        }
        assertEquals(ChapterImportFailure.UNSUPPORTED_FILE, failure("a/notes.txt", 1).code)
        service.upload(owner, session, "a.cbz", 90, ByteArrayInputStream(ByteArray(90)))
        assertEquals(ChapterImportFailure.SESSION_TOO_LARGE, failure("b.cbz", 70, declared = false).code)
        // Replacing an upload counts once.
        service.upload(owner, session, "a.cbz", 50, ByteArrayInputStream(ByteArray(50)))
        service.upload(owner, session, "b.cbz", 50, ByteArrayInputStream(ByteArray(50)))
        assertEquals(2, service.session(owner, session).session.uploadedFiles)
        assertEquals(100, service.session(owner, session).session.uploadedBytes)
        assertEquals(ChapterImportFailure.TOO_MANY_FILES, failure("c.cbz", 1).code)
        assertEquals(
            listOf("upload/a.cbz", "upload/b.cbz"),
            limited.downloads
                .resolve("staging/imports/$session")
                .tree()
                .sorted(),
        )
    }

    @Test
    fun `a large upload is streamed to disk without being held in memory`() {
        val service = fixture.service()
        val owner = fixture.user("curator")
        val session = service.start(owner).session.id
        val size = 256L * 1024 * 1024
        val stream =
            object : java.io.InputStream() {
                var left = size

                override fun read(): Int = if (left-- > 0) 0 else -1

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int {
                    if (left <= 0) return -1
                    val count = minOf(length.toLong(), left).toInt()
                    left -= count
                    return count
                }
            }
        val threads =
            java.lang.management.ManagementFactory
                .getThreadMXBean() as com.sun.management.ThreadMXBean
        val before = threads.getThreadAllocatedBytes(Thread.currentThread().threadId())
        assertEquals(size, service.upload(owner, session, "big.cbz", null, stream).bytes)
        val allocated = threads.getThreadAllocatedBytes(Thread.currentThread().threadId()) - before
        // Holding the upload would allocate at least its size; streaming allocates a few buffers.
        assertTrue(allocated < size / 16, "allocated $allocated bytes for a $size byte upload")
        assertEquals(size, Files.size(fixture.downloads.resolve("staging/imports/$session/upload/big.cbz")))
        service.discard(owner, session)
    }
}
