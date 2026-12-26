package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SolverPageDelivery
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.domain.models.source.session.UserAgentOrigin
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.storage.elements
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.InterventionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.QueueEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RuntimeSessionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourcePreferencesTable
import app.mangahappiness.infrastructure.storage.scalar
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert

internal class SettingsPersistenceAdapter(
    private val db: BusinessDatabase,
    private val events: QueueEventWriter,
) : SettingsStore {
    override fun settings(): DownloadSettings =
        db.read {
            val row = SettingsTable.selectAll().where { SettingsTable.id eq 1 }.single()
            DownloadSettings(
                row[SettingsTable.maxSources],
                row[SettingsTable.maxPages],
                row[SettingsTable.splitTarget],
                row[SettingsTable.saveCbz] == 1,
                row[SettingsTable.splitTall] == 1,
                storedSettingsImageEncoding(row[SettingsTable.imageFormat], row[SettingsTable.imageQuality]),
                row[SettingsTable.imageQuality],
                storedSourceFormats(row[SettingsTable.imageSourceFormats]),
            )
        }

    override fun saveSettings(settings: DownloadSettings) =
        db.write {
            SettingsTable.update({ SettingsTable.id eq 1 }) {
                it[maxSources] = settings.maxSources
                it[maxPages] = settings.maxPages
                it[splitTarget] = settings.splitTargetHeightPx
                it[saveCbz] = settings.saveAsCbz.bit()
                it[splitTall] = settings.splitTallImages.bit()
                it[imageFormat] = settings.imageEncoding.storedFormat()
                it[imageQuality] = settings.imageQuality
                it[imageSourceFormats] = sourceFormatsColumn(settings.imageSourceFormats)
            }
            events.append("settings", null)
        }

    override fun preferences(sourceId: String): Map<String, Any?> =
        db.read {
            SourcePreferencesTable
                .selectAll()
                .where { SourcePreferencesTable.sourceId eq sourceId }
                .singleOrNull()
                ?.let { row ->
                    (JsonValues.parse(row[SourcePreferencesTable.valuesJson]) as? JsonObject)
                        .orEmpty()
                        .mapValues { (_, value) -> JsonValues.plain(value) }
                }.orEmpty()
        }

    override fun savePreferences(
        sourceId: String,
        values: Map<String, Any?>,
    ) = db.write {
        val json = JsonValues.encode(values)
        SourcePreferencesTable.upsert(SourcePreferencesTable.sourceId, onUpdate = { it[SourcePreferencesTable.valuesJson] = json }) {
            it[SourcePreferencesTable.sourceId] = sourceId
            it[valuesJson] = json
        }
        events.append("preferences", null)
    }
}

internal class PublicStatePersistence(
    private val db: BusinessDatabase,
    private val events: QueueEventWriter,
    private val domainEvents: DomainEventWriter? = null,
) {
    /**
     * Keeps the newest snapshot of a runner session. The runner keeps a session's generation across
     * its processes and only advances it, but numbers snapshot revisions from 1 again in every
     * process: a newer generation replaces the row whatever its revision, and the revision orders
     * snapshots only within one generation.
     */
    fun saveSession(session: SourceSession) =
        db.write {
            if (!isCurrent(session.sourceId, session.sourceRevision)) return@write
            val existing = RuntimeSessionsTable.selectAll().where { RuntimeSessionsTable.externalId eq session.id }.any()
            if (existing) {
                val changed =
                    RuntimeSessionsTable.update({
                        (RuntimeSessionsTable.externalId eq session.id) and
                            (
                                (RuntimeSessionsTable.generation less session.generation) or
                                    (
                                        (RuntimeSessionsTable.generation eq session.generation) and
                                            (RuntimeSessionsTable.revision less session.revision)
                                    )
                            )
                    }) {
                        it[sourceId] = session.sourceId
                        it[generation] = session.generation
                        it[revision] = session.revision
                        it[status] = session.status
                        it[sourceRevision] = session.sourceRevision
                        it.fillIdentity(session)
                    }
                if (changed == 0) return@write
            } else {
                RuntimeSessionsTable.insert {
                    it[externalId] = session.id
                    it[sourceId] = session.sourceId
                    it[generation] = session.generation
                    it[revision] = session.revision
                    it[status] = session.status
                    it[sourceRevision] = session.sourceRevision
                    it.fillIdentity(session)
                }
            }
            events.append("session", null)
        }

    /**
     * The runner no longer holds the sessions outside [running]: nothing delivers their pages, and the next process
     * numbers their snapshots from 1 again, so its first one must not look older than the last of the ended process.
     */
    fun endSessions(running: Set<String>) {
        val ended =
            db.read {
                RuntimeSessionsTable
                    .selectAll()
                    .where { RuntimeSessionsTable.revision greater 0L }
                    .associate { it[RuntimeSessionsTable.externalId] to (it[RuntimeSessionsTable.deliverySolver] != null) }
                    .filterKeys { it !in running }
            }
        if (ended.isEmpty()) return
        db.write {
            RuntimeSessionsTable.update({ RuntimeSessionsTable.externalId inList ended.keys }) {
                it[revision] = 0
                it[deliverySolver] = null
                it[deliveryUntil] = null
            }
            if (ended.values.any { it }) events.append("session", null)
        }
    }

    private fun UpdateBuilder<*>.fillIdentity(session: SourceSession) {
        this[RuntimeSessionsTable.ownUserAgent] = session.ownUserAgent.bit()
        this[RuntimeSessionsTable.userAgentOrigin] = session.userAgentOrigin?.name
        this[RuntimeSessionsTable.deliverySolver] = session.pageDelivery?.solver
        this[RuntimeSessionsTable.deliveryUntil] = session.pageDelivery?.until
    }

    fun sessions(): List<SourceSession> =
        db.read {
            RuntimeSessionsTable.selectAll().orderBy(RuntimeSessionsTable.sourceId to SortOrder.ASC).map {
                SourceSession(
                    it[RuntimeSessionsTable.externalId],
                    it[RuntimeSessionsTable.sourceId],
                    it[RuntimeSessionsTable.generation],
                    it[RuntimeSessionsTable.revision],
                    it[RuntimeSessionsTable.status],
                    it[RuntimeSessionsTable.sourceRevision],
                    it[RuntimeSessionsTable.ownUserAgent] == 1,
                    it[RuntimeSessionsTable.userAgentOrigin]?.let(UserAgentOrigin::valueOf),
                    it[RuntimeSessionsTable.deliverySolver]?.let { solver ->
                        SolverPageDelivery(solver, checkNotNull(it[RuntimeSessionsTable.deliveryUntil]))
                    },
                )
            }
        }

    fun saveIntervention(intervention: Intervention) =
        db.write {
            if (!isCurrent(intervention.sourceId, intervention.sourceRevision)) return@write
            val operationsJson = JsonValues.encode(intervention.operationIds)
            val browserAvailable = intervention.browserAvailable.bit()
            if (InterventionsTable.selectAll().where { InterventionsTable.externalId eq intervention.id }.any()) {
                val changed =
                    InterventionsTable.update({
                        (InterventionsTable.externalId eq intervention.id) and (InterventionsTable.revision less intervention.revision)
                    }) {
                        it[state] = intervention.state
                        it[reason] = intervention.reason
                        it[InterventionsTable.operationsJson] = operationsJson
                        it[revision] = intervention.revision
                        it[updatedAt] = intervention.updatedAt
                        it[InterventionsTable.browserAvailable] = browserAvailable
                        it[sourceRevision] = intervention.sourceRevision
                        it[endReason] = intervention.endReason
                    }
                if (changed == 0) return@write
            } else {
                InterventionsTable.insert {
                    it[externalId] = intervention.id
                    it[sessionId] = intervention.sessionId
                    it[sourceId] = intervention.sourceId
                    it[state] = intervention.state
                    it[reason] = intervention.reason
                    it[InterventionsTable.operationsJson] = operationsJson
                    it[revision] = intervention.revision
                    it[updatedAt] = intervention.updatedAt
                    it[InterventionsTable.browserAvailable] = browserAvailable
                    it[sourceRevision] = intervention.sourceRevision
                    it[endReason] = intervention.endReason
                }
            }
            events.append("intervention", null)
            // An intervention needs a person once, whatever the number of pages it blocks.
            if (intervention.state in setOf("WAITING_FOR_BROWSER", "WAITING_FOR_HUMAN") ||
                (intervention.state == "VALIDATING" && intervention.browserAvailable)
            ) {
                domainEvents?.append("intervention.required", intervention.id, null, mapOf("interventionId" to intervention.id))
            }
        }

    fun dismissFinishedInterventions() {
        db.write {
            val changed =
                InterventionsTable.update({
                    (InterventionsTable.dismissed eq 0) and (InterventionsTable.state inList Intervention.TERMINAL_STATES)
                }) { it[dismissed] = 1 }
            if (changed > 0) events.append("intervention", null)
        }
    }

    fun interventions(includeDismissed: Boolean): List<Intervention> =
        db.read {
            val query = InterventionsTable.selectAll()
            if (!includeDismissed) query.where { InterventionsTable.dismissed eq 0 }
            query.orderBy(InterventionsTable.updatedAt to SortOrder.DESC).map {
                Intervention(
                    it[InterventionsTable.externalId],
                    it[InterventionsTable.sessionId],
                    it[InterventionsTable.sourceId],
                    it[InterventionsTable.state],
                    it[InterventionsTable.reason],
                    JsonValues
                        .parse(it[InterventionsTable.operationsJson])
                        .elements()
                        .map(::scalar),
                    it[InterventionsTable.revision],
                    it[InterventionsTable.updatedAt],
                    it[InterventionsTable.browserAvailable] == 1,
                    it[InterventionsTable.sourceRevision],
                    endReason = it[InterventionsTable.endReason],
                )
            }
        }

    private fun isCurrent(
        sourceId: String,
        revision: String?,
    ): Boolean =
        revision == null ||
            SourceInstallationsTable
                .selectAll()
                .where { SourceInstallationsTable.sourceId eq sourceId }
                .singleOrNull()
                ?.get(SourceInstallationsTable.revision) == revision
}

/** Appends to the queue event log inside the caller's transaction. */
internal class QueueEventWriter(
    private val now: () -> Long,
) {
    fun append(
        kind: String,
        jobId: String?,
    ) {
        QueueEventsTable.insert {
            it[QueueEventsTable.kind] = kind
            it[QueueEventsTable.jobId] = jobId
            it[createdAt] = now()
        }
    }
}
