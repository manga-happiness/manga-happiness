package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.SourcePageDeliveryView
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.application.stores.SourcePageDeliveryStore

/** Whether a challenge solver may deliver the pages of each source when its site refuses the server; off by default. */
class SourcePageDeliveryService(
    private val store: SourcePageDeliveryStore,
    private val installations: SourceInstallationStore,
    private val supported: () -> Boolean?,
    /** The saved sources changed: the running runner learns it at once. */
    private val changed: () -> Unit = {},
) {
    fun view(sourceId: String): SourcePageDeliveryView {
        installations.installation(sourceId) ?: throw notInstalled()
        return SourcePageDeliveryView(sourceId in store.pageDeliverySources(), supported())
    }

    fun save(
        sourceId: String,
        allowed: Boolean,
    ): SourcePageDeliveryView {
        if (!store.savePageDelivery(sourceId, allowed)) throw notInstalled()
        changed()
        return SourcePageDeliveryView(allowed, supported())
    }

    private fun notInstalled() = SourceFailure("SOURCE_NOT_INSTALLED")
}
