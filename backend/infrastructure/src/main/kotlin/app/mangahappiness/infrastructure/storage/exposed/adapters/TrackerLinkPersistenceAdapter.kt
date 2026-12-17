package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.PendingTrackerOperation
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.application.stores.TrackerLinkStore
import app.mangahappiness.domain.models.tracker.TrackerLink
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import app.mangahappiness.domain.models.tracker.TrackerWorkKey
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerConnectionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerLinksTable
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerOperationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

/** Work links and their queued sends in short write transactions; both go away with their connection. */
internal class TrackerLinkPersistenceAdapter(
    private val db: BusinessDatabase,
    private val now: () -> Long = System::currentTimeMillis,
    private val nextId: () -> String = { UUID.randomUUID().toString() },
) : TrackerLinkStore {
    override fun links(
        userId: String,
        work: TrackerWorkKey,
    ): List<TrackerLink> =
        db.read {
            val user = user(userId)
            val owned =
                TrackerConnectionsTable
                    .selectAll()
                    .where { TrackerConnectionsTable.userId eq user }
                    .orderBy(TrackerConnectionsTable.createdAt to SortOrder.ASC, TrackerConnectionsTable.id to SortOrder.ASC)
                    .associate { it[TrackerConnectionsTable.id] to it[TrackerConnectionsTable.publicId] }
            if (owned.isEmpty()) return@read emptyList()
            val connections = owned.keys
            val found =
                when (work) {
                    is TrackerWorkKey.Library -> {
                        TrackerLinksTable
                            .selectAll()
                            .where {
                                (TrackerLinksTable.connectionId inList connections) and (TrackerLinksTable.libraryId eq work.libraryId)
                            }
                    }

                    is TrackerWorkKey.Source -> {
                        TrackerLinksTable
                            .selectAll()
                            .where {
                                (TrackerLinksTable.connectionId inList connections) and TrackerLinksTable.libraryId.isNull() and
                                    (TrackerLinksTable.sourceId eq work.sourceId) and (TrackerLinksTable.mangaId eq work.mangaId)
                            }
                    }
                }.orderBy(TrackerLinksTable.id to SortOrder.ASC).toList()
            found.map { link(it, owned.getValue(it[TrackerLinksTable.connectionId])) }
        }

    override fun libraryLinks(
        userId: String,
        connectionId: String,
    ): List<TrackerLink> =
        db.read {
            val connection = connection(userId, connectionId)
            TrackerLinksTable
                .selectAll()
                .where { (TrackerLinksTable.connectionId eq connection) and TrackerLinksTable.libraryId.isNotNull() }
                .orderBy(TrackerLinksTable.id to SortOrder.ASC)
                .map { link(it, connectionId) }
        }

    override fun save(
        userId: String,
        connectionId: String,
        work: TrackerWorkKey,
        remote: TrackerWork,
    ): TrackerLink =
        db.write {
            val connection = connection(userId, connectionId)
            val time = now()
            val existing = find(connection, work)
            val id =
                if (existing == null) {
                    TrackerLinksTable.insert {
                        it[publicId] = nextId()
                        it[TrackerLinksTable.connectionId] = connection
                        it[libraryId] = (work as? TrackerWorkKey.Library)?.libraryId
                        it[sourceId] = (work as? TrackerWorkKey.Source)?.sourceId
                        it[mangaId] = (work as? TrackerWorkKey.Source)?.mangaId
                        it[remoteId] = remote.remoteId
                        it[remoteTitle] = remote.title.take(MAX_TITLE)
                        it[remoteUrl] = remote.url
                        it[remoteChapters] = remote.chapters
                        it[remoteProgress] = null
                        it[revision] = 1L
                        it[lastSyncAt] = null
                        it[lastError] = null
                        it[createdAt] = time
                        it[updatedAt] = time
                    } get TrackerLinksTable.id
                } else {
                    val key = existing[TrackerLinksTable.id]
                    TrackerLinksTable.update({ TrackerLinksTable.id eq key }) {
                        it[remoteId] = remote.remoteId
                        it[remoteTitle] = remote.title.take(MAX_TITLE)
                        it[remoteUrl] = remote.url
                        it[remoteChapters] = remote.chapters
                        it[remoteProgress] = null
                        it[lastSyncAt] = null
                        it[lastError] = null
                        it[revision] = revision + 1
                        it[updatedAt] = time
                    }
                    key
                }
            TrackerOperationsTable.deleteWhere { TrackerOperationsTable.linkId eq id }
            link(linkById(id) ?: error("Tracker link $id vanished"), connectionId)
        }

    override fun delete(
        userId: String,
        connectionId: String,
        work: TrackerWorkKey,
    ): Boolean =
        db.write {
            val row = find(connection(userId, connectionId), work) ?: return@write false
            val id = row[TrackerLinksTable.id]
            TrackerLinksTable.deleteWhere { TrackerLinksTable.id eq id }
            true
        }

    override fun recordSync(
        linkId: String,
        remoteProgress: Int?,
        error: String?,
    ) = db.write {
        val row = linkByPublicId(linkId) ?: return@write
        val time = now()
        TrackerLinksTable.update({ TrackerLinksTable.id eq row[TrackerLinksTable.id] }) {
            if (remoteProgress != null) it[TrackerLinksTable.remoteProgress] = remoteProgress
            it[lastError] = error?.take(MAX_ERROR)
            it[lastSyncAt] = time
        }
        Unit
    }

    override fun enqueue(
        linkId: String,
        linkRevision: Long,
        target: Int,
        now: Long,
        cap: Boolean,
        bound: Int?,
        manual: Boolean,
    ) = db.write {
        val link = linkByPublicId(linkId)?.takeIf { it[TrackerLinksTable.revision] == linkRevision } ?: return@write
        val linkKey = link[TrackerLinksTable.id]
        val time = now
        val pending = TrackerOperationsTable.selectAll().where { TrackerOperationsTable.linkId eq linkKey }.singleOrNull()
        val mode = cap.bit()
        val flag = manual.bit()
        var targetChapters = pending?.get(TrackerOperationsTable.targetChapters) ?: target
        var capBound = pending?.get(TrackerOperationsTable.capBound)
        var manualFlag = pending?.get(TrackerOperationsTable.manual) ?: 0
        when {
            pending == null || pending[TrackerOperationsTable.cap] != mode || (cap && bound == null) -> {
                targetChapters = target
                capBound = if (cap) bound else null
                manualFlag = flag
            }

            !cap -> {
                targetChapters = maxOf(targetChapters, target)
                manualFlag = maxOf(manualFlag, flag)
            }

            bound == targetChapters -> {
                targetChapters = target
            }

            else -> {
                return@write
            }
        }
        if (pending == null) {
            TrackerOperationsTable.insert {
                it[TrackerOperationsTable.linkId] = linkKey
                it[TrackerOperationsTable.linkRevision] = linkRevision
                it[TrackerOperationsTable.targetChapters] = targetChapters
                it[attempts] = 0
                it[nextAttemptAt] = time
                it[lastError] = null
                it[createdAt] = time
                it[updatedAt] = time
                it[TrackerOperationsTable.cap] = mode
                it[TrackerOperationsTable.capBound] = capBound
                it[TrackerOperationsTable.manual] = manualFlag
            }
        } else {
            TrackerOperationsTable.update({ TrackerOperationsTable.id eq pending[TrackerOperationsTable.id] }) {
                it[TrackerOperationsTable.linkRevision] = linkRevision
                it[TrackerOperationsTable.targetChapters] = targetChapters
                it[attempts] = 0
                it[nextAttemptAt] = time
                it[lastError] = null
                it[updatedAt] = time
                it[TrackerOperationsTable.cap] = mode
                it[TrackerOperationsTable.capBound] = capBound
                it[TrackerOperationsTable.manual] = manualFlag
            }
        }
        Unit
    }

    override fun pendingOperation(linkId: String): PendingTrackerOperation? =
        db.read {
            val link = linkByPublicId(linkId) ?: return@read null
            TrackerOperationsTable
                .selectAll()
                .where { TrackerOperationsTable.linkId eq link[TrackerLinksTable.id] }
                .singleOrNull()
                ?.let(::pending)
        }

    override fun dueOperations(
        now: Long,
        limit: Int,
    ): List<PendingTrackerOperation> =
        db.read {
            TrackerOperationsTable
                .selectAll()
                .where { TrackerOperationsTable.nextAttemptAt lessEq now }
                .orderBy(TrackerOperationsTable.nextAttemptAt to SortOrder.ASC, TrackerOperationsTable.id to SortOrder.ASC)
                .limit(DUE_BATCH)
                .toList()
                .take(limit)
                .mapNotNull(::pending)
        }

    private fun pending(operation: ResultRow): PendingTrackerOperation? {
        val link = linkById(operation[TrackerOperationsTable.linkId]) ?: return null
        val connection =
            TrackerConnectionsTable
                .selectAll()
                .where { TrackerConnectionsTable.id eq link[TrackerLinksTable.connectionId] }
                .singleOrNull() ?: return null
        val owner =
            UsersTable
                .selectAll()
                .where { UsersTable.id eq connection[TrackerConnectionsTable.userId] }
                .singleOrNull() ?: return null
        return PendingTrackerOperation(
            operation[TrackerOperationsTable.id],
            owner[UsersTable.publicId],
            connection[TrackerConnectionsTable.publicId],
            link[TrackerLinksTable.publicId],
            operation[TrackerOperationsTable.linkRevision],
            key(link),
            link[TrackerLinksTable.remoteId],
            operation[TrackerOperationsTable.targetChapters],
            operation[TrackerOperationsTable.attempts],
            operation[TrackerOperationsTable.cap] == 1,
            operation[TrackerOperationsTable.capBound],
            operation[TrackerOperationsTable.manual] == 1,
        )
    }

    override fun linkRevision(linkId: String): Long? = db.read { linkByPublicId(linkId)?.get(TrackerLinksTable.revision) }

    override fun finishOperation(operationId: Int) =
        db.write {
            TrackerOperationsTable.deleteWhere { TrackerOperationsTable.id eq operationId }
            Unit
        }

    override fun dropOperation(linkId: String) =
        db.write {
            val link = linkByPublicId(linkId) ?: return@write
            val key = link[TrackerLinksTable.id]
            TrackerOperationsTable.deleteWhere { TrackerOperationsTable.linkId eq key }
            Unit
        }

    override fun retryOperation(
        operationId: Int,
        attempts: Int,
        nextAttemptAt: Long,
        error: String,
    ) = db.write {
        val exists = TrackerOperationsTable.selectAll().where { TrackerOperationsTable.id eq operationId }.any()
        if (!exists) return@write
        val time = now()
        TrackerOperationsTable.update({ TrackerOperationsTable.id eq operationId }) {
            it[TrackerOperationsTable.attempts] = attempts
            it[TrackerOperationsTable.nextAttemptAt] = nextAttemptAt
            it[lastError] = error.take(MAX_ERROR)
            it[updatedAt] = time
        }
        Unit
    }

    private fun find(
        connection: Int,
        work: TrackerWorkKey,
    ): ResultRow? =
        when (work) {
            is TrackerWorkKey.Library -> {
                TrackerLinksTable
                    .selectAll()
                    .where { (TrackerLinksTable.connectionId eq connection) and (TrackerLinksTable.libraryId eq work.libraryId) }
                    .singleOrNull()
            }

            is TrackerWorkKey.Source -> {
                TrackerLinksTable
                    .selectAll()
                    .where {
                        (TrackerLinksTable.connectionId eq connection) and TrackerLinksTable.libraryId.isNull() and
                            (TrackerLinksTable.sourceId eq work.sourceId) and (TrackerLinksTable.mangaId eq work.mangaId)
                    }.singleOrNull()
            }
        }

    private fun connection(
        userId: String,
        connectionId: String,
    ): Int {
        val user = user(userId)
        return TrackerConnectionsTable
            .selectAll()
            .where { (TrackerConnectionsTable.userId eq user) and (TrackerConnectionsTable.publicId eq connectionId) }
            .singleOrNull()
            ?.get(TrackerConnectionsTable.id) ?: throw TrackerRuleViolation(TrackerRuleViolation.CONNECTION_NOT_FOUND)
    }

    private fun linkByPublicId(linkId: String): ResultRow? =
        TrackerLinksTable.selectAll().where { TrackerLinksTable.publicId eq linkId }.singleOrNull()

    private fun linkById(id: Int): ResultRow? = TrackerLinksTable.selectAll().where { TrackerLinksTable.id eq id }.singleOrNull()

    private fun key(row: ResultRow): TrackerWorkKey =
        row[TrackerLinksTable.libraryId]?.let(TrackerWorkKey::Library)
            ?: TrackerWorkKey.Source(checkNotNull(row[TrackerLinksTable.sourceId]), checkNotNull(row[TrackerLinksTable.mangaId]))

    private fun link(
        row: ResultRow,
        connectionId: String,
    ) = TrackerLink(
        row[TrackerLinksTable.publicId],
        connectionId,
        key(row),
        row[TrackerLinksTable.remoteId],
        row[TrackerLinksTable.remoteTitle],
        row[TrackerLinksTable.remoteUrl],
        row[TrackerLinksTable.remoteChapters],
        row[TrackerLinksTable.remoteProgress],
        row[TrackerLinksTable.revision],
        row[TrackerLinksTable.lastSyncAt],
        row[TrackerLinksTable.lastError],
        TrackerOperationsTable.selectAll().where { TrackerOperationsTable.linkId eq row[TrackerLinksTable.id] }.any(),
    )

    private fun user(publicId: String): Int =
        UsersTable
            .selectAll()
            .where { UsersTable.publicId eq publicId }
            .singleOrNull()
            ?.get(UsersTable.id) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)

    private companion object {
        const val MAX_TITLE = 1024
        const val MAX_ERROR = 128
        const val DUE_BATCH = 20
    }
}
