package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.source.AvailableSource

interface SourcePackageStore {
    fun publish(
        operationId: String,
        source: AvailableSource,
        cancelled: () -> Boolean,
    )

    fun releaseStaging(operationId: String)

    fun collect(referencedHashes: Set<String>)
}
