package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.ports.ChapterMaintenanceOperation
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.services.ChapterMaintenanceAdministration
import app.mangahappiness.application.services.ChapterMaintenanceService
import app.mangahappiness.application.services.ContainerOperation
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.application.services.ImageFormatOperation
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.infrastructure.logging.MdcWorkLog
import app.mangahappiness.infrastructure.storage.HeaderImageInspector

/**
 * The bulk maintenance of downloaded chapters: its durable runs, one operation per kind, the service
 * the background worker runs (see `ChapterMaintenanceRunner`) and the administration the routes call.
 */
class ChapterMaintenanceModule(
    registry: ComponentRegistry,
    stores: PersistenceModule,
    downloads: DownloadModule,
    images: ImageEngine,
) {
    val store: ChapterMaintenanceStore = stores.stored()

    /** The operation of each kind of run. */
    val operations: Map<ChapterMaintenanceKind, ChapterMaintenanceOperation> =
        mapOf(
            ChapterMaintenanceKind.IMAGE_FORMAT to
                ImageFormatOperation(stores.downloaded, downloads.outputRewriter, ImageEncodingWriter(images, HeaderImageInspector())),
            ChapterMaintenanceKind.CONTAINER to ContainerOperation(stores.downloaded, downloads.outputRewriter),
        )

    /** Processes the chapters of the active run, one at a time, yielding to download processing. */
    val service =
        registry.add(
            ChapterMaintenanceService(
                store,
                stores.downloaded,
                operations,
                downloads.processing,
                MdcWorkLog(),
            ),
        )

    /** Starts, cancels and reads maintenance runs (administrators only). */
    val administration = registry.add(ChapterMaintenanceAdministration(store, service))
}
