package app.mangahappiness.domain.models.download

import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.source.SourceReference

data class DownloadJob(
    val id: String,
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val mangaTitle: String,
    val chapterName: String,
    val chapterReference: SourceReference,
    val options: OutputOptions,
    val status: JobStatus = JobStatus.QUEUED,
    val createdAt: Long,
    val updatedAt: Long,
    val operationId: String? = null,
    val sessionId: String? = null,
    val interventionId: String? = null,
    val errorCode: String? = null,
    val warning: String? = null,
    val sourcePageCount: Int = 0,
    val outputFileCount: Int = 0,
    val revision: Long = 1,
    val failures: Int = 0,
    val nextAttemptAt: Long = 0,
    val refreshPages: Boolean = false,
    /** Admission-owned metadata and opaque cover reference, independent of catalog retention. */
    val mangaSnapshot: Manga? = null,
    val sourceRevision: String? = null,
    val libraryId: String? = null,
    /** The canonical number of the chapter, when it has one. */
    val chapterNumber: String? = null,
    val origin: JobOrigin = JobOrigin.MANUAL,
    /** The discovery that admitted an automatic job. */
    val discoveryId: String? = null,
    /**
     * The platform chapter key recorded at admission for a chapter of a library work; null
     * for works outside the library. It never changes; the source identity names the version downloaded.
     */
    val chapterKey: String? = null,
)
