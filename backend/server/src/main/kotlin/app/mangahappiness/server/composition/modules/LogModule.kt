package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.models.LogSettings
import app.mangahappiness.application.services.LogQueryService
import app.mangahappiness.application.stores.LogSettingsStore
import app.mangahappiness.infrastructure.logging.LogBuffer
import app.mangahappiness.infrastructure.logging.LogBufferAppender

/**
 * The administrators' log screen: the in-memory buffer, fed by the root logger since [attach]
 * (before the database opens, at the default size), sized from the saved setting once the database
 * is open, and the query service. Closing the components detaches the appender.
 */
class LogModule(
    registry: ComponentRegistry,
    stores: PersistenceModule,
    val buffer: LogBuffer,
) {
    private val settings = stores.stored<LogSettingsStore>()
    val service = registry.add(LogQueryService(buffer, settings))

    init {
        buffer.resize(runCatching { settings.logSettings() }.getOrElse { LogSettings() }.bufferBytes)
    }

    companion object {
        /** A buffer of the default size attached to the root logger until [registry] closes. */
        fun attach(registry: ComponentRegistry): LogBuffer {
            val buffer = registry.add(LogBuffer(LogSettings().bufferBytes))
            registry.add(LogBufferAppender.attach(buffer))
            return buffer
        }
    }
}
