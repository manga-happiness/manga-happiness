package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.SourceManagementFailure
import app.mangahappiness.application.stores.SourceCatalogStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.SourceAdmissionBarrier
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceJobCleanup
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.domain.models.source.repository.RepositoryOffer
import app.mangahappiness.domain.models.source.repository.SourceRepository
import app.mangahappiness.infrastructure.storage.SourceCatalogJson
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.InterventionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.JobsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.PagesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.QueueEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RuntimeSessionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceAdmissionBarriersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceJobCleanupTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceOffersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceOperationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourcePageDeliveryTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourcePreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceProxyModesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceRepositoriesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

internal class SourceCatalogPersistenceAdapter(
    private val db: BusinessDatabase,
    private val nextId: () -> String = { UUID.randomUUID().toString() },
) : SourceCatalogStore {
    override fun repositories(): List<SourceRepository> =
        db.read {
            SourceRepositoriesTable
                .selectAll()
                .orderBy(SourceRepositoriesTable.createdAt to SortOrder.ASC, SourceRepositoriesTable.externalId to SortOrder.ASC)
                .map(::sourceRepository)
        }

    override fun repository(id: String): SourceRepository? = db.read { repositoryRow(id)?.let(::sourceRepository) }

    override fun registerRepository(repository: SourceRepository): SourceRepository =
        db.write {
            val existing = repositoryByUrl(repository.url)
            if (existing != null) return@write sourceRepository(existing)
            check(repositoryRow(repository.id) == null) { "Source repository already exists" }
            SourceRepositoriesTable.insert {
                it[externalId] = repository.id
                it[url] = repository.url
                it[createdAt] = repository.createdAt
                it[revision] = repository.revision
                it[queryRevision] = 0
                it[catalogRevision] = 0
                it[lastAttemptAt] = null
                it[lastSuccessAt] = null
                it[errorCode] = null
                it[name] = null
                it[previousUrlsJson] = "[]"
            }
            sourceRepository(checkNotNull(repositoryRow(repository.id)))
        }

    override fun updateRepositoryUrl(
        id: String,
        url: String,
        expectedRevision: Long,
    ): SourceRepository =
        db.write {
            val row = repositoryRow(id) ?: throw SourceManagementFailure("REPOSITORY_NOT_FOUND")
            if (row[SourceRepositoriesTable.revision] != expectedRevision) throw SourceManagementFailure("STALE_REPOSITORY")
            if (repositoryByUrl(url)?.get(SourceRepositoriesTable.externalId)?.let { it != id } == true) {
                throw SourceManagementFailure("REPOSITORY_URL_CONFLICT")
            }
            val key = row[SourceRepositoriesTable.id]
            val currentUrl = row[SourceRepositoriesTable.url]
            if (currentUrl != url) {
                val terminal = SourceOperationPhase.entries.filter { it.terminal }.map { it.name }
                val inUse =
                    SourceOperationsTable
                        .selectAll()
                        .where { (SourceOperationsTable.repositoryId eq id) and (SourceOperationsTable.phase notInList terminal) }
                        .any()
                if (inUse) throw SourceManagementFailure("REPOSITORY_IN_USE")
                val previousUrls =
                    SourceCatalogJson.encodeUrls(
                        (SourceCatalogJson.decodeUrls(row[SourceRepositoriesTable.previousUrlsJson]) + currentUrl).distinct(),
                    )
                SourceRepositoriesTable.update({ SourceRepositoriesTable.id eq key }) {
                    it[previousUrlsJson] = previousUrls
                    it[SourceRepositoriesTable.url] = url
                    it[name] = null
                    it[queryRevision] = row[SourceRepositoriesTable.queryRevision] + 1
                    it[catalogRevision] = 0
                    it[lastAttemptAt] = null
                    it[lastSuccessAt] = null
                    it[errorCode] = null
                }
                SourceOffersTable.deleteWhere { SourceOffersTable.repositoryId eq id }
            }
            SourceRepositoriesTable.update({ SourceRepositoriesTable.id eq key }) {
                it[revision] = row[SourceRepositoriesTable.revision] + 1
            }
            sourceRepository(checkNotNull(repositoryRow(id)))
        }

    override fun removeRepository(id: String) =
        db.write {
            SourceRepositoriesTable.deleteWhere { SourceRepositoriesTable.externalId eq id }
            Unit
        }

    override fun beginRefresh(
        id: String,
        now: Long,
    ): SourceRepository? =
        db.write {
            val row = repositoryRow(id) ?: return@write null
            SourceRepositoriesTable.update({ SourceRepositoriesTable.id eq row[SourceRepositoriesTable.id] }) {
                it[queryRevision] = row[SourceRepositoriesTable.queryRevision] + 1
                it[revision] = row[SourceRepositoriesTable.revision] + 1
                it[lastAttemptAt] = now
            }
            sourceRepository(checkNotNull(repositoryRow(id)))
        }

    override fun completeRefresh(
        id: String,
        queryRevision: Long,
        sources: List<AvailableSource>,
        now: Long,
        name: String?,
    ): Boolean {
        val offers = sources.map { NewOffer(nextId(), it.descriptor.id, SourceCatalogJson.encode(it)) }
        return db.write {
            val row = repositoryRow(id) ?: return@write false
            if (row[SourceRepositoriesTable.queryRevision] != queryRevision) return@write false
            SourceRepositoriesTable.update({ SourceRepositoriesTable.id eq row[SourceRepositoriesTable.id] }) {
                it[SourceRepositoriesTable.name] = name
                it[catalogRevision] = queryRevision
                it[lastSuccessAt] = now
                it[errorCode] = null
                it[revision] = row[SourceRepositoriesTable.revision] + 1
            }
            SourceOffersTable.deleteWhere { SourceOffersTable.repositoryId eq id }
            SourceOffersTable.batchInsert(offers, shouldReturnGeneratedValues = false) { offer ->
                this[SourceOffersTable.externalId] = offer.id
                this[SourceOffersTable.repositoryId] = id
                this[SourceOffersTable.sourceId] = offer.sourceId
                this[SourceOffersTable.catalogRevision] = queryRevision
                this[SourceOffersTable.obtainedAt] = now
                this[SourceOffersTable.packageJson] = offer.packageJson
            }
            val repositoryUrl = row[SourceRepositoriesTable.url]
            for (offer in offers) {
                val installation =
                    SourceInstallationsTable
                        .selectAll()
                        .where { SourceInstallationsTable.sourceId eq offer.sourceId }
                        .singleOrNull() ?: continue
                if (installation[SourceInstallationsTable.repositoryId] == null &&
                    SourceOriginKind.valueOf(installation[SourceInstallationsTable.originKind]) == SourceOriginKind.REPOSITORY &&
                    installation[SourceInstallationsTable.originUrl] == repositoryUrl
                ) {
                    SourceInstallationsTable.update({ SourceInstallationsTable.id eq installation[SourceInstallationsTable.id] }) {
                        it[repositoryId] = id
                    }
                }
            }
            true
        }
    }

    override fun failRefresh(
        id: String,
        queryRevision: Long,
        errorCode: String,
        now: Long,
    ): Boolean =
        db.write {
            val row = repositoryRow(id) ?: return@write false
            if (row[SourceRepositoriesTable.queryRevision] != queryRevision) return@write false
            SourceRepositoriesTable.update({ SourceRepositoriesTable.id eq row[SourceRepositoriesTable.id] }) {
                it[SourceRepositoriesTable.errorCode] = errorCode
                it[lastAttemptAt] = now
                it[revision] = row[SourceRepositoriesTable.revision] + 1
            }
            true
        }

    override fun offers(repositoryId: String?): List<RepositoryOffer> =
        db.read {
            if (repositoryId != null) {
                SourceOffersTable
                    .selectAll()
                    .where { SourceOffersTable.repositoryId eq repositoryId }
                    .orderBy(SourceOffersTable.sourceId to SortOrder.ASC)
                    .map(::repositoryOffer)
            } else {
                SourceOffersTable
                    .selectAll()
                    .orderBy(SourceOffersTable.repositoryId to SortOrder.ASC, SourceOffersTable.sourceId to SortOrder.ASC)
                    .map(::repositoryOffer)
            }
        }

    override fun offersOf(sourceIds: Collection<String>): List<RepositoryOffer> =
        if (sourceIds.isEmpty()) {
            emptyList()
        } else {
            db.read {
                sourceIds.distinct().chunked(400).flatMap { chunk ->
                    SourceOffersTable
                        .selectAll()
                        .where { SourceOffersTable.sourceId inList chunk }
                        .orderBy(SourceOffersTable.repositoryId to SortOrder.ASC, SourceOffersTable.sourceId to SortOrder.ASC)
                        .map(::repositoryOffer)
                }
            }
        }

    override fun offer(id: String): RepositoryOffer? =
        db.read {
            SourceOffersTable
                .selectAll()
                .where { SourceOffersTable.externalId eq id }
                .singleOrNull()
                ?.let(::repositoryOffer)
        }

    private fun repositoryRow(id: String): ResultRow? =
        SourceRepositoriesTable.selectAll().where { SourceRepositoriesTable.externalId eq id }.singleOrNull()

    private fun repositoryByUrl(url: String): ResultRow? =
        SourceRepositoriesTable.selectAll().where { SourceRepositoriesTable.url eq url }.singleOrNull()

    private class NewOffer(
        val id: String,
        val sourceId: String,
        val packageJson: String,
    )
}

internal class SourceInstallationPersistenceAdapter(
    private val db: BusinessDatabase,
    private val chapterUpdates: ChapterUpdateEvents? = null,
) : SourceInstallationStore {
    override fun <T> read(block: () -> T): T = db.read(block)

    override fun installations(): List<SourceInstallation> =
        db.read {
            SourceInstallationsTable
                .selectAll()
                .orderBy(SourceInstallationsTable.sourceId to SortOrder.ASC)
                .map(::sourceInstallation)
        }

    override fun installation(sourceId: String): SourceInstallation? = db.read { installationRow(sourceId)?.let(::sourceInstallation) }

    override fun createInstallation(installation: SourceInstallation): Boolean =
        db.write {
            if (installationRow(installation.sourceId) != null) return@write false
            SourceInstallationsTable.insert { writeInstallation(it, installation) }
            true
        }

    override fun replaceInstallation(
        installation: SourceInstallation,
        expectedRevision: String,
    ): Boolean =
        db.write {
            SourceInstallationsTable.update({
                (SourceInstallationsTable.sourceId eq installation.sourceId) and (SourceInstallationsTable.revision eq expectedRevision)
            }) { writeInstallation(it, installation) } == 1
        }

    override fun removeInstallation(
        sourceId: String,
        expectedRevision: String,
    ): Boolean = db.write { removeRevision(sourceId, expectedRevision) == 1 }

    override fun operations(): List<SourceLifecycleOperation> =
        db.read {
            SourceOperationsTable
                .selectAll()
                .orderBy(SourceOperationsTable.createdAt to SortOrder.ASC, SourceOperationsTable.externalId to SortOrder.ASC)
                .map(::sourceOperation)
        }

    override fun operation(id: String): SourceLifecycleOperation? = db.read { operationRow(id)?.let(::sourceOperation) }

    override fun beginOperation(operation: SourceLifecycleOperation): Boolean =
        db.write {
            require(!operation.phase.terminal && operation.revision == 1L)
            val installedRevision = installationRow(operation.sourceId)?.get(SourceInstallationsTable.revision)
            if (installedRevision != operation.expectedInstallationRevision ||
                (operation.kind == SourceOperationKind.INSTALL) != (installedRevision == null) ||
                operationRow(operation.id) != null || barrierRow(operation.sourceId) != null ||
                SourceOperationsTable
                    .selectAll()
                    .where {
                        (SourceOperationsTable.sourceId eq operation.sourceId) and
                            (SourceOperationsTable.phase notInList terminalOperations.map { it.name })
                    }.any()
            ) {
                return@write false
            }
            SourceOperationsTable.insert { writeOperation(it, operation) }
            SourceAdmissionBarriersTable.insert {
                it[sourceId] = operation.sourceId
                it[operationId] = operation.id
                it[kind] = operation.kind.name
            }
            if (operation.kind == SourceOperationKind.UNINSTALL) beginUninstall(operation)
            true
        }

    private fun beginUninstall(operation: SourceLifecycleOperation) {
        val open =
            JobsTable
                .selectAll()
                .where { (JobsTable.sourceId eq operation.sourceId) and (JobsTable.status notInList terminalJobs.map { it.name }) }
                .orderBy(JobsTable.id to SortOrder.ASC)
                .toList()
        for (job in open) {
            val cancelledRevision = job[JobsTable.revision] + 1
            JobsTable.update({ JobsTable.id eq job[JobsTable.id] }) {
                it[status] = JobStatus.CANCELLED.name
                it[errorCode] = "SOURCE_UNINSTALLED"
                it[revision] = cancelledRevision
                it[updatedAt] = operation.updatedAt
            }
            chapterUpdates?.changed(job[JobsTable.libraryId])
            SourceJobCleanupTable.insert {
                it[operationId] = operation.id
                it[jobId] = job[JobsTable.externalId]
                it[SourceJobCleanupTable.cancelledRevision] = cancelledRevision
                it[complete] = 0
                it[errorCode] = null
            }
        }
        QueueEventsTable.insert {
            it[kind] = "source-uninstall"
            it[jobId] = null
            it[createdAt] = operation.updatedAt
        }
    }

    override fun cleanupJobs(operationId: String): List<SourceJobCleanup> =
        db.read {
            SourceJobCleanupTable
                .selectAll()
                .where { SourceJobCleanupTable.operationId eq operationId }
                .orderBy(SourceJobCleanupTable.jobId to SortOrder.ASC)
                .map {
                    SourceJobCleanup(
                        it[SourceJobCleanupTable.operationId],
                        it[SourceJobCleanupTable.jobId],
                        it[SourceJobCleanupTable.cancelledRevision],
                        it[SourceJobCleanupTable.complete] == 1,
                        it[SourceJobCleanupTable.errorCode],
                    )
                }
        }

    override fun saveCleanup(cleanup: SourceJobCleanup) =
        db.write {
            val row =
                SourceJobCleanupTable
                    .selectAll()
                    .where { (SourceJobCleanupTable.operationId eq cleanup.operationId) and (SourceJobCleanupTable.jobId eq cleanup.jobId) }
                    .singleOrNull() ?: return@write
            if (row[SourceJobCleanupTable.cancelledRevision] != cleanup.cancelledRevision || row[SourceJobCleanupTable.complete] == 1) {
                return@write
            }
            SourceJobCleanupTable.update({ SourceJobCleanupTable.id eq row[SourceJobCleanupTable.id] }) {
                it[complete] = cleanup.complete.bit()
                it[errorCode] = cleanup.errorCode
            }
            if (!cleanup.complete) return@write
            PagesTable.update({ PagesTable.jobId eq cleanup.jobId }) {
                it[status] = PageStatus.FAILED.name
                it[fileName] = null
                it[bytes] = null
                it[checksum] = null
                it[contentType] = null
                it[operationId] = null
                it[leaseOwner] = null
                it[leaseExpiresAt] = null
                it[errorCode] = "SOURCE_UNINSTALLED"
            }
            val job = JobsTable.selectAll().where { JobsTable.externalId eq cleanup.jobId }.singleOrNull()
            if (job != null && job[JobsTable.status] == JobStatus.CANCELLED.name && job[JobsTable.errorCode] == "SOURCE_UNINSTALLED") {
                JobsTable.update({ JobsTable.id eq job[JobsTable.id] }) {
                    it[sourcePageCount] = 0
                    it[outputFileCount] = 0
                    it[operationId] = null
                    it[sessionId] = null
                    it[interventionId] = null
                    it[revision] = job[JobsTable.revision] + 1
                }
            }
        }

    override fun completeRemoval(operation: SourceLifecycleOperation): Boolean =
        db.write {
            require(operation.kind == SourceOperationKind.UNINSTALL && operation.phase == SourceOperationPhase.SUCCEEDED)
            val current = operationRow(operation.id)?.let(::sourceOperation) ?: return@write false
            val expected = current.expectedInstallationRevision
            if (current.kind != SourceOperationKind.UNINSTALL || current.sourceId != operation.sourceId ||
                current.revision != operation.revision - 1 || current.phase.terminal ||
                barrierRow(current.sourceId)?.get(SourceAdmissionBarriersTable.operationId) != current.id ||
                expected != operation.expectedInstallationRevision ||
                installationRow(current.sourceId)?.get(SourceInstallationsTable.revision) != expected || expected == null ||
                SourceJobCleanupTable
                    .selectAll()
                    .where { (SourceJobCleanupTable.operationId eq current.id) and (SourceJobCleanupTable.complete eq 0) }
                    .any()
            ) {
                return@write false
            }
            if (removeRevision(current.sourceId, expected) != 1) return@write false
            val entries =
                ServerLibraryEntriesTable
                    .selectAll()
                    .where { ServerLibraryEntriesTable.sourceId eq current.sourceId }
                    .toList()
            for (entry in entries) {
                ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.id eq entry[ServerLibraryEntriesTable.id] }) {
                    it[sourceId] = null
                    it[mangaId] = null
                    it[sourceRevision] = null
                    it[bindingRevision] = entry[ServerLibraryEntriesTable.bindingRevision] + 1
                    it[membershipRevision] = UUID.randomUUID().toString().replace("-", "")
                }
            }
            SourcePreferencesTable.deleteWhere { SourcePreferencesTable.sourceId eq current.sourceId }
            clearPublicState(current.sourceId)
            transition(current, operation.copy(errorCode = null))
        }

    override fun completeActivation(
        operation: SourceLifecycleOperation,
        installation: SourceInstallation,
    ): Boolean =
        db.write {
            require(operation.phase == SourceOperationPhase.SUCCEEDED && installation.operationId == operation.id)
            val current = operationRow(operation.id)?.let(::sourceOperation) ?: return@write false
            if (current.phase.terminal || current.cancelRequested || current.revision != operation.revision - 1 ||
                current.sourceId != installation.sourceId ||
                current.sourceId != operation.sourceId || current.targetRevision != installation.revision ||
                current.target?.hash != installation.source.hash ||
                barrierRow(current.sourceId)?.get(SourceAdmissionBarriersTable.operationId) != current.id ||
                installationRow(current.sourceId)?.get(SourceInstallationsTable.revision) != current.expectedInstallationRevision
            ) {
                return@write false
            }
            val origin =
                current.originUrl?.let { url ->
                    SourceRepositoriesTable
                        .selectAll()
                        .where { SourceRepositoriesTable.url eq url }
                        .singleOrNull()
                        ?.get(SourceRepositoriesTable.externalId)
                }
            clearPublicState(current.sourceId)
            val activated = installation.copy(repositoryId = origin)
            val existing = installationRow(current.sourceId)
            if (existing == null) {
                SourceInstallationsTable.insert { writeInstallation(it, activated) }
            } else {
                SourceInstallationsTable.update({ SourceInstallationsTable.id eq existing[SourceInstallationsTable.id] }) {
                    writeInstallation(it, activated)
                }
            }
            val offers = SourceOffersTable.selectAll().where { SourceOffersTable.sourceId eq current.sourceId }.toList()
            for (offer in offers) {
                val source = SourceCatalogJson.decode(offer[SourceOffersTable.packageJson])
                SourceOffersTable.update({ SourceOffersTable.id eq offer[SourceOffersTable.id] }) {
                    it[packageJson] = SourceCatalogJson.encode(source.copy(newerThanInstalled = false))
                }
            }
            transition(current, operation.copy(errorCode = null, preparedHash = installation.source.hash))
        }

    override fun saveOperation(
        operation: SourceLifecycleOperation,
        expectedRevision: Long,
    ): Boolean =
        db.write {
            require(expectedRevision in 1 until Long.MAX_VALUE && operation.revision == expectedRevision + 1)
            val current = operationRow(operation.id)?.let(::sourceOperation) ?: return@write false
            if (current.sourceId != operation.sourceId || current.revision != expectedRevision || current.phase.terminal) {
                return@write false
            }
            transition(current, operation)
        }

    override fun barrier(sourceId: String): SourceAdmissionBarrier? = db.read { barrierRow(sourceId)?.let(::admissionBarrier) }

    override fun barriers(): List<SourceAdmissionBarrier> =
        db.read {
            SourceAdmissionBarriersTable
                .selectAll()
                .orderBy(SourceAdmissionBarriersTable.sourceId to SortOrder.ASC)
                .map(::admissionBarrier)
        }

    private fun admissionBarrier(row: ResultRow) =
        SourceAdmissionBarrier(
            row[SourceAdmissionBarriersTable.sourceId],
            row[SourceAdmissionBarriersTable.operationId],
            SourceOperationKind.valueOf(row[SourceAdmissionBarriersTable.kind]),
        )

    private fun transition(
        current: SourceLifecycleOperation,
        next: SourceLifecycleOperation,
    ): Boolean {
        val advanced =
            SourceOperationsTable.update({
                (SourceOperationsTable.externalId eq current.id) and (SourceOperationsTable.sourceId eq current.sourceId) and
                    (SourceOperationsTable.revision eq current.revision) and
                    (SourceOperationsTable.phase notInList terminalOperations.map { it.name })
            }) { it[revision] = revision + 1L }
        check(advanced == 1)
        val saved =
            current.copy(
                phase = next.phase,
                updatedAt = next.updatedAt,
                revision = next.revision,
                preparedHash = next.preparedHash,
                errorCode = next.errorCode,
                cancelRequested = next.cancelRequested,
            )
        val key = checkNotNull(operationRow(current.id))[SourceOperationsTable.id]
        SourceOperationsTable.update({ SourceOperationsTable.id eq key }) { writeOperation(it, saved) }
        if (next.phase.terminal) {
            SourceAdmissionBarriersTable.deleteWhere {
                (SourceAdmissionBarriersTable.sourceId eq current.sourceId) and (SourceAdmissionBarriersTable.operationId eq current.id)
            }
        }
        return true
    }

    private fun clearPublicState(sourceId: String) {
        InterventionsTable.deleteWhere { InterventionsTable.sourceId eq sourceId }
        RuntimeSessionsTable.deleteWhere { RuntimeSessionsTable.sourceId eq sourceId }
    }

    private fun removeRevision(
        sourceId: String,
        revision: String,
    ): Int {
        val removed =
            SourceInstallationsTable.deleteWhere {
                (SourceInstallationsTable.sourceId eq sourceId) and (SourceInstallationsTable.revision eq revision)
            }
        if (removed == 1) {
            SourceProxyModesTable.deleteWhere { SourceProxyModesTable.sourceId eq sourceId }
            SourcePageDeliveryTable.deleteWhere { SourcePageDeliveryTable.sourceId eq sourceId }
        }
        return removed
    }

    private fun installationRow(sourceId: String): ResultRow? =
        SourceInstallationsTable.selectAll().where { SourceInstallationsTable.sourceId eq sourceId }.singleOrNull()

    private fun operationRow(id: String): ResultRow? =
        SourceOperationsTable.selectAll().where { SourceOperationsTable.externalId eq id }.singleOrNull()

    private fun barrierRow(sourceId: String): ResultRow? =
        SourceAdmissionBarriersTable.selectAll().where { SourceAdmissionBarriersTable.sourceId eq sourceId }.singleOrNull()

    private companion object {
        val terminalOperations = SourceOperationPhase.entries.filter { it.terminal }
        val terminalJobs = JobStatus.entries.filter { it.terminal }
    }
}

private fun sourceRepository(row: ResultRow) =
    SourceRepository(
        row[SourceRepositoriesTable.externalId],
        row[SourceRepositoriesTable.url],
        row[SourceRepositoriesTable.createdAt],
        row[SourceRepositoriesTable.revision],
        row[SourceRepositoriesTable.queryRevision],
        row[SourceRepositoriesTable.catalogRevision],
        row[SourceRepositoriesTable.lastAttemptAt],
        row[SourceRepositoriesTable.lastSuccessAt],
        row[SourceRepositoriesTable.errorCode],
        row[SourceRepositoriesTable.name],
        SourceCatalogJson.decodeUrls(row[SourceRepositoriesTable.previousUrlsJson]),
    )

private fun repositoryOffer(row: ResultRow) =
    RepositoryOffer(
        row[SourceOffersTable.externalId],
        row[SourceOffersTable.repositoryId],
        row[SourceOffersTable.catalogRevision],
        row[SourceOffersTable.obtainedAt],
        SourceCatalogJson.decode(row[SourceOffersTable.packageJson]),
    )

/** Writes every column of [installation] into an insert or a whole-row update of `source_installations`. */
private fun writeInstallation(
    statement: UpdateBuilder<*>,
    installation: SourceInstallation,
) {
    statement[SourceInstallationsTable.sourceId] = installation.sourceId
    statement[SourceInstallationsTable.revision] = installation.revision
    statement[SourceInstallationsTable.repositoryId] = installation.repositoryId
    statement[SourceInstallationsTable.originKind] = installation.originKind.name
    statement[SourceInstallationsTable.originUrl] = installation.originUrl
    statement[SourceInstallationsTable.packageJson] = SourceCatalogJson.encode(installation.source)
    statement[SourceInstallationsTable.nsfw] = installation.source.nsfw
    statement[SourceInstallationsTable.version] = installation.source.descriptor.version
    statement[SourceInstallationsTable.hash] = installation.source.hash
    statement[SourceInstallationsTable.installedAt] = installation.installedAt
    statement[SourceInstallationsTable.status] = installation.status.name
    statement[SourceInstallationsTable.operationId] = installation.operationId
    statement[SourceInstallationsTable.errorCode] = installation.errorCode
}

private fun sourceInstallation(row: ResultRow) =
    SourceInstallation(
        row[SourceInstallationsTable.sourceId],
        row[SourceInstallationsTable.revision],
        SourceOriginKind.valueOf(row[SourceInstallationsTable.originKind]),
        row[SourceInstallationsTable.repositoryId],
        row[SourceInstallationsTable.originUrl],
        SourceCatalogJson.decode(row[SourceInstallationsTable.packageJson]),
        row[SourceInstallationsTable.installedAt],
        InstallationStatus.valueOf(row[SourceInstallationsTable.status]),
        row[SourceInstallationsTable.operationId],
        row[SourceInstallationsTable.errorCode],
    )

/** Writes every column of [operation] into an insert or a whole-row update of `source_operations`. */
private fun writeOperation(
    statement: UpdateBuilder<*>,
    operation: SourceLifecycleOperation,
) {
    statement[SourceOperationsTable.externalId] = operation.id
    statement[SourceOperationsTable.sourceId] = operation.sourceId
    statement[SourceOperationsTable.kind] = operation.kind.name
    statement[SourceOperationsTable.phase] = operation.phase.name
    statement[SourceOperationsTable.expectedInstallationRevision] = operation.expectedInstallationRevision
    statement[SourceOperationsTable.targetRevision] = operation.targetRevision
    statement[SourceOperationsTable.targetJson] = operation.target?.let(SourceCatalogJson::encode)
    statement[SourceOperationsTable.repositoryId] = operation.repositoryId
    statement[SourceOperationsTable.originUrl] = operation.originUrl
    statement[SourceOperationsTable.createdAt] = operation.createdAt
    statement[SourceOperationsTable.updatedAt] = operation.updatedAt
    statement[SourceOperationsTable.revision] = operation.revision
    statement[SourceOperationsTable.preparedHash] = operation.preparedHash
    statement[SourceOperationsTable.errorCode] = operation.errorCode
    statement[SourceOperationsTable.cancelRequested] = operation.cancelRequested.bit()
    statement[SourceOperationsTable.offerId] = operation.selectedOfferId
}

private fun sourceOperation(row: ResultRow) =
    SourceLifecycleOperation(
        row[SourceOperationsTable.externalId],
        row[SourceOperationsTable.sourceId],
        SourceOperationKind.valueOf(row[SourceOperationsTable.kind]),
        SourceOperationPhase.valueOf(row[SourceOperationsTable.phase]),
        row[SourceOperationsTable.expectedInstallationRevision],
        row[SourceOperationsTable.targetRevision],
        row[SourceOperationsTable.targetJson]?.let(SourceCatalogJson::decode),
        row[SourceOperationsTable.repositoryId],
        row[SourceOperationsTable.originUrl],
        row[SourceOperationsTable.createdAt],
        row[SourceOperationsTable.updatedAt],
        row[SourceOperationsTable.revision],
        row[SourceOperationsTable.preparedHash],
        row[SourceOperationsTable.errorCode],
        row[SourceOperationsTable.cancelRequested] == 1,
        row[SourceOperationsTable.offerId],
    )
