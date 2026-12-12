package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.services.OutboundProxyService
import app.mangahappiness.application.services.WebhookContexts
import app.mangahappiness.application.services.WebhookCoordinator
import app.mangahappiness.application.services.WebhookService
import app.mangahappiness.application.stores.WebhookStore
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.infrastructure.webhooks.HttpWebhookSender
import app.mangahappiness.infrastructure.webhooks.MustacheWebhookRenderer

/** Webhooks: deliveries are created from domain events and sent outside the operations that produced them. */
class WebhookModule(
    registry: ComponentRegistry,
    stores: PersistenceModule,
    publicBase: String,
    proxies: OutboundProxyService,
) {
    private val store: WebhookStore = stores.stored()
    val sender = registry.add(HttpWebhookSender(route = { proxies.route(ProxyCategory.WEBHOOKS) }))
    private val renderer = registry.add(MustacheWebhookRenderer())
    private val contexts = registry.add(WebhookContexts(stores.library, stores.queue, stores.automation, stores.categories, publicBase))
    val service = registry.add(WebhookService(store, renderer, sender, contexts, stores.categories, stores.users))
    val deliveries = registry.add(WebhookCoordinator(store, renderer, sender, contexts, stores.categories, stores.users))
}
