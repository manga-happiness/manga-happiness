package app.mangahappiness.application.stores

import app.mangahappiness.application.models.OutboundProxyEdit
import app.mangahappiness.application.models.OutboundProxyList
import app.mangahappiness.application.models.ProxyCredentials
import app.mangahappiness.application.models.SourceProxyEdit
import app.mangahappiness.domain.models.proxies.SourceProxyConfiguration

interface OutboundProxyStore {
    fun <T> read(block: () -> T): T

    fun <T> write(block: () -> T): T

    /** Appends the durable plan change event within the caller's write transaction. */
    fun recordPlanChange()

    fun list(): OutboundProxyList

    /** Returns false when the list revision no longer matches. */
    fun replaceList(
        expectedRevision: Long,
        entries: List<OutboundProxyEdit>,
    ): Boolean

    fun sourceModes(): Map<String, SourceProxyConfiguration>

    /** A null expected revision requires an absent row, which represents inheritance. */
    fun saveSourceMode(
        sourceId: String,
        expectedRevision: Long?,
        edit: SourceProxyEdit,
    ): Boolean

    fun removeSourceMode(
        sourceId: String,
        expectedRevision: Long?,
    ): Boolean

    fun listCredentials(proxyId: String): ProxyCredentials?

    fun sourceCredentials(sourceId: String): ProxyCredentials?
}
