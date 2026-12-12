package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.repositories.CatalogRepository
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.services.SelectionService
import app.mangahappiness.application.stores.CatalogCacheSettingsStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.application.stores.SourceCatalogStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryChapterRecords
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.QueueEventWriter
import app.mangahappiness.infrastructure.storage.exposed.adapters.QueuePersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.SourceCatalogPersistenceAdapter
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.ExtensionContext
import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneId

/** Fixed key of the throwaway test databases; never a deployment key. */
internal const val TEST_SECRETS_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="

@ExtendWith(ClosePersistenceFixtures::class)
internal annotation class WithPersistence

internal class ClosePersistenceFixtures : AfterEachCallback {
    override fun afterEach(context: ExtensionContext) {
        val fixtures = opened.get()
        opened.remove()
        fixtures.asReversed().forEach { it.close() }
    }

    companion object {
        val opened: ThreadLocal<MutableList<AutoCloseable>> = ThreadLocal.withInitial { mutableListOf() }
    }
}

/**
 * A business database at [path] opened like the application opens it: migrated, validated against
 * the mapping and checked against [secretsKey]. [migrationLocations] adds Flyway fixtures.
 */
internal class PersistenceFixture(
    private val path: Path,
    migrationLocations: List<String> = listOf(BusinessPersistence.MIGRATIONS),
    secretsKey: String = TEST_SECRETS_KEY,
    now: () -> Long = System::currentTimeMillis,
) {
    val persistence =
        BusinessPersistence(
            "jdbc:sqlite:${path.toUri()}?foreign_keys=on&journal_mode=WAL&busy_timeout=5000",
            secretsKey,
            path.resolveSibling("${path.fileName}-covers"),
            now = now,
            migrationLocations = migrationLocations,
        ).also { ClosePersistenceFixtures.opened.get().add(it) }

    fun <T : Any> bean(type: Class<T>): T = persistence.component(type)

    inline fun <reified T : Any> bean(): T = bean(T::class.java)

    /** Runs [block] in one write transaction, as an adapter method does. */
    fun write(block: () -> Unit) = persistence.db.write(block)

    fun persistedBytes(): String =
        listOf(path, path.resolveSibling("${path.fileName}-wal"))
            .filter(Files::exists)
            .joinToString { Files.readAllBytes(it).toString(Charsets.ISO_8859_1) }
}

internal class BusinessRepositories(
    fixture: PersistenceFixture,
    clock: (() -> Long)? = null,
) : QueueStore by if (clock == null) {
        fixture.bean<QueuePersistenceAdapter>()
    } else {
        QueuePersistenceAdapter(fixture.persistence.db, QueueEventWriter(clock), fixture.bean(), clock)
    },
    SettingsStore by fixture.bean(),
    DownloadedChapterStore by fixture.bean(),
    CatalogRepository by fixture.bean(),
    LibraryRepository by fixture.bean<LibraryPersistenceAdapter>(),
    CatalogCacheSettingsStore by fixture.bean<LibraryPersistenceAdapter>(),
    SelectionService {
    override fun selection(
        sourceId: String,
        mangaId: String,
        chapterIds: List<String>,
    ): MangaDetails {
        val manga = manga(sourceId, mangaId) ?: throw QueueFailure("CATALOG_EXPIRED")
        val chapters = chapterIds.map { chapter(sourceId, mangaId, it) ?: throw QueueFailure("CATALOG_EXPIRED") }
        return MangaDetails(manga, chapters)
    }
}

internal class SourceRepositories(
    fixture: PersistenceFixture,
    nextId: (() -> String)? = null,
) : SourceCatalogStore by if (nextId == null) {
        fixture.bean<SourceCatalogPersistenceAdapter>()
    } else {
        SourceCatalogPersistenceAdapter(fixture.persistence.db, nextId)
    },
    SourceInstallationStore by fixture.bean()

internal fun libraryRepository(
    fixture: PersistenceFixture,
    now: (() -> Long)? = null,
    checkZone: ZoneId? = null,
): LibraryPersistenceAdapter =
    if (now == null && checkZone == null) {
        fixture.bean()
    } else {
        LibraryPersistenceAdapter(
            fixture.persistence.db,
            now ?: System::currentTimeMillis,
            chapters = LibraryChapterRecords(),
            checkZone = checkZone ?: ZoneId.systemDefault(),
        )
    }

/**
 * Registers the downloaded chapter a completed [job] produced, at [relativePath] (the processor's
 * place for it by default), as the job's completion would.
 */
internal fun DownloadedChapterStore.downloadedBy(
    job: DownloadJob,
    relativePath: String = "library/manga-work-12345678/chapter-c-${job.id}${if (job.options.saveAsCbz) ".cbz" else ""}",
    createdAt: Long = job.updatedAt,
): DownloadedChapter =
    register(
        DownloadedChapter(
            id = job.id,
            libraryId = job.libraryId,
            chapterKey = job.chapterKey,
            sourceId = job.sourceId,
            mangaId = job.mangaId,
            chapterId = job.chapterId,
            chapterNumber = job.chapterNumber,
            mangaTitle = job.mangaTitle,
            chapterName = job.chapterName,
            relativePath = relativePath,
            format = OutputFormat.of(job.options.saveAsCbz),
            fileCount = job.outputFileCount,
            bytes = 0,
            origin = DownloadOrigin.DOWNLOADED,
            createdAt = createdAt,
        ),
    ).chapter
