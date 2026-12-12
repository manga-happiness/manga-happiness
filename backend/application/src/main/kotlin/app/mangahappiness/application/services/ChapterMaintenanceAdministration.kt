package app.mangahappiness.application.services

import app.mangahappiness.application.ChapterMaintenanceFailure
import app.mangahappiness.application.models.ChapterMaintenanceOverview
import app.mangahappiness.application.models.ChapterMaintenanceStartResult
import app.mangahappiness.application.models.ChapterMaintenanceStatus
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import java.util.UUID

/**
 * What an administrator does with the chapter maintenance: start an image format or a container
 * conversion, cancel the active run and read the runs of each kind. Starting records the run with
 * its chapters before anything is processed and only wakes the worker ([ChapterMaintenanceService]);
 * cancelling records the request and signals the chapter in progress. Nothing here touches files or
 * the image engine.
 *
 * Invariants:
 * - Only one run of any kind is active: a start while one is running or cancelling fails with
 *   [ChapterMaintenanceFailure.ALREADY_RUNNING] and changes nothing.
 * - An invalid request fails with its validation code before anything is recorded.
 */
class ChapterMaintenanceAdministration(
    private val store: ChapterMaintenanceStore,
    private val maintenance: ChapterMaintenanceService,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /**
     * Starts converting to [format] (`JPEG`, `WEBP` or `PNG`, case ignored) at [quality] (1 to 100 for
     * JPEG and WebP, none for PNG) the images whose real format is in [sourceFormats] (format names,
     * case ignored; every format when null) of the downloaded chapters of [categoryIds] (every
     * downloaded chapter when empty). Fails with [ChapterMaintenanceFailure.INVALID_FORMAT],
     * [ChapterMaintenanceFailure.INVALID_QUALITY], [ChapterMaintenanceFailure.EMPTY_SOURCE_FORMATS],
     * [ChapterMaintenanceFailure.INVALID_SOURCE_FORMATS], [ChapterMaintenanceFailure.CATEGORY_NOT_FOUND]
     * or [ChapterMaintenanceFailure.ALREADY_RUNNING].
     */
    fun startImageFormat(
        format: String,
        quality: Int?,
        categoryIds: Collection<String>,
        requestedBy: String?,
        sourceFormats: Collection<String>? = null,
    ): ChapterMaintenanceRun {
        val target =
            ImageFormat.entries.firstOrNull { it.name.equals(format.trim(), ignoreCase = true) }
                ?: throw ChapterMaintenanceFailure(ChapterMaintenanceFailure.INVALID_FORMAT)
        val task =
            try {
                val sources =
                    sourceFormats?.let { names -> ImageConversionTarget.sourcesOf(names.map { it.trim().uppercase() }) }
                        ?: ImageConversionTarget.ALL_SOURCE_FORMATS
                ChapterMaintenanceTask.ImageFormat(ImageEncoding.of(target, quality), sources)
            } catch (violation: ImageEncodingRuleViolation) {
                throw ChapterMaintenanceFailure(
                    when (violation.code) {
                        ImageEncodingRuleViolation.INVALID_QUALITY -> ChapterMaintenanceFailure.INVALID_QUALITY
                        ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS -> ChapterMaintenanceFailure.EMPTY_SOURCE_FORMATS
                        ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS -> ChapterMaintenanceFailure.INVALID_SOURCE_FORMATS
                        else -> ChapterMaintenanceFailure.INVALID_FORMAT
                    },
                )
            }
        return start(task, categoryIds, requestedBy)
    }

    /**
     * Starts moving the downloaded chapters of [categoryIds] (every downloaded chapter when empty) to
     * [target] (`CBZ` or `FOLDER`, case ignored). Fails with
     * [ChapterMaintenanceFailure.INVALID_TARGET], [ChapterMaintenanceFailure.CATEGORY_NOT_FOUND] or
     * [ChapterMaintenanceFailure.ALREADY_RUNNING].
     */
    fun startContainer(
        target: String,
        categoryIds: Collection<String>,
        requestedBy: String?,
    ): ChapterMaintenanceRun {
        val container =
            OutputFormat.entries.firstOrNull { it.name.equals(target.trim(), ignoreCase = true) }
                ?: throw ChapterMaintenanceFailure(ChapterMaintenanceFailure.INVALID_TARGET)
        return start(ChapterMaintenanceTask.Container(container), categoryIds, requestedBy)
    }

    private fun start(
        task: ChapterMaintenanceTask,
        categoryIds: Collection<String>,
        requestedBy: String?,
    ): ChapterMaintenanceRun =
        when (val result = store.start(newId(), task, categoryIds.toSet(), requestedBy, now())) {
            is ChapterMaintenanceStartResult.Started -> result.run.also { maintenance.wake() }

            is ChapterMaintenanceStartResult.Busy -> throw ChapterMaintenanceFailure(ChapterMaintenanceFailure.ALREADY_RUNNING)

            is ChapterMaintenanceStartResult.UnknownCategories -> throw ChapterMaintenanceFailure(
                ChapterMaintenanceFailure.CATEGORY_NOT_FOUND,
            )
        }

    /**
     * Requests the cancellation of the active run, of any kind, and signals it; idempotent. Returns
     * the active run (cancelling), or null when none was active.
     */
    fun cancel(): ChapterMaintenanceRun? {
        val run = store.requestCancel()
        if (run?.state == ChapterMaintenanceState.CANCELLING) maintenance.cancel(run.id)
        return run
    }

    /**
     * The run of each kind (the active one, or else the latest finished one), with the chapter in
     * progress of the run being processed.
     */
    fun overview(): ChapterMaintenanceOverview =
        ChapterMaintenanceOverview(status(ChapterMaintenanceKind.IMAGE_FORMAT), status(ChapterMaintenanceKind.CONTAINER))

    private fun status(kind: ChapterMaintenanceKind): ChapterMaintenanceStatus? =
        store.current(kind)?.let { run -> ChapterMaintenanceStatus(run, maintenance.progress()?.takeIf { it.runId == run.id }) }

    /**
     * A number that grows with every change of any run and of the chapter in progress: the stored
     * revision plus the in-memory count of progress changes (one per file); 0 before the first run.
     * After a restart the count starts again, but the stored revision only grows.
     */
    fun revision(): Long = store.revision() + maintenance.progressChanges()
}
