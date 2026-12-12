package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.webhook.WebhookEvent
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhookEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhooksTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select

/** Records the subscriptions eligible at the queue's durable completion boundary. */
internal class PersonalDownloadWebhookEvents(
    private val categories: CategoryStore,
    private val outbox: DomainEventWriter,
) {
    fun append(job: DownloadJob) {
        val id = job.libraryId ?: LibraryWorks.libraryId(job.sourceId, job.mangaId) ?: return
        val kind = WebhookEvent.DOWNLOAD_COMPLETED_IN_MY_LIBRARY.wire
        val subscribed = eligiblePersonalWebhooks(kind, id)
        if (subscribed.isEmpty()) return
        val categoryIds = categories.categoriesOf(id)
        val eligible = subscribed.filter { categories.rule(CategoryUse.webhook(it)).admits(categoryIds) }
        if (eligible.isEmpty()) return
        outbox.append(
            kind,
            "${job.id}:${job.revision}",
            id,
            DownloadEventPayloads.of(job) + ("eligibleWebhooks" to eligible),
        )
    }

    /** Enabled webhooks of enabled users subscribed to [kind] whose personal library holds [libraryId]. */
    private fun eligiblePersonalWebhooks(
        kind: String,
        libraryId: String,
    ): List<String> =
        WebhookEventsTable
            .join(WebhooksTable, JoinType.INNER, WebhookEventsTable.webhookId, WebhooksTable.webhookId)
            .join(UsersTable, JoinType.INNER, WebhooksTable.userId, UsersTable.publicId)
            .join(UserLibraryEntriesTable, JoinType.INNER, UsersTable.id, UserLibraryEntriesTable.userId)
            .select(WebhooksTable.webhookId)
            .where {
                (WebhookEventsTable.kind eq kind) and (UserLibraryEntriesTable.libraryId eq libraryId) and
                    (WebhooksTable.enabled eq 1) and (UsersTable.disabled eq 0)
            }.map { it[WebhooksTable.webhookId] }
}
