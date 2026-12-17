package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.DueLibrarySync
import app.mangahappiness.application.models.StoredTrackerConnection
import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.stores.TrackerConnectionStore
import app.mangahappiness.domain.models.tracker.TrackerConnection
import app.mangahappiness.domain.models.tracker.TrackerConnectionState
import app.mangahappiness.domain.models.tracker.TrackerLibrarySync
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerConnectionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

/**
 * Tracker connections of each user in short write transactions, each with its credential encrypted
 * in the same row and bound to that connection; rows go away with their user.
 */
internal class TrackerConnectionPersistenceAdapter(
    private val db: BusinessDatabase,
    private val cipher: SecretCipher,
    private val now: () -> Long = System::currentTimeMillis,
    private val nextId: () -> String = { UUID.randomUUID().toString() },
) : TrackerConnectionStore {
    override fun connections(userId: String): List<TrackerConnection> =
        db.read {
            val user = user(userId)
            TrackerConnectionsTable
                .selectAll()
                .where { TrackerConnectionsTable.userId eq user }
                .orderBy(TrackerConnectionsTable.createdAt to SortOrder.ASC, TrackerConnectionsTable.id to SortOrder.ASC)
                .map(::connection)
        }

    override fun find(
        userId: String,
        connectionId: String,
    ): StoredTrackerConnection? = db.read { owned(user(userId), connectionId)?.let(::stored) }

    override fun byAccount(
        userId: String,
        provider: String,
        accountId: String,
    ): StoredTrackerConnection? =
        db.read {
            val user = user(userId)
            TrackerConnectionsTable
                .selectAll()
                .where {
                    (TrackerConnectionsTable.userId eq user) and (TrackerConnectionsTable.provider eq provider) and
                        (TrackerConnectionsTable.accountId eq accountId)
                }.singleOrNull()
                ?.let(::stored)
        }

    override fun create(
        userId: String,
        provider: String,
        account: TrackerAccount,
        credentials: TrackerCredentials,
    ): TrackerConnection =
        db.write {
            val time = now()
            val publicId = nextId()
            val user = user(userId)
            val id =
                TrackerConnectionsTable.insert {
                    it[TrackerConnectionsTable.publicId] = publicId
                    it[TrackerConnectionsTable.userId] = user
                    it[TrackerConnectionsTable.provider] = provider
                    it[accountId] = account.id
                    it[accountName] = account.name.take(MAX_NAME)
                    it[state] = TrackerConnectionState.CONNECTED.wire
                    it[sendOnRead] = 1
                    it[syncOnOpen] = 0
                    seal(it, publicId, credentials)
                    it[createdAt] = time
                    it[updatedAt] = time
                } get TrackerConnectionsTable.id
            connection(byId(id))
        }

    override fun renew(
        userId: String,
        connectionId: String,
        account: TrackerAccount,
        credentials: TrackerCredentials,
    ): TrackerConnection =
        db.write {
            val row = entity(userId, connectionId)
            val id = row[TrackerConnectionsTable.id]
            val publicId = row[TrackerConnectionsTable.publicId]
            val time = now()
            TrackerConnectionsTable.update({ TrackerConnectionsTable.id eq id }) {
                it[accountName] = account.name.take(MAX_NAME)
                it[state] = TrackerConnectionState.CONNECTED.wire
                it[updatedAt] = time
                seal(it, publicId, credentials)
            }
            connection(byId(id))
        }

    override fun saveCredentials(
        connectionId: String,
        credentials: TrackerCredentials,
    ) = db.write {
        val row = byPublicId(connectionId) ?: return@write
        val publicId = row[TrackerConnectionsTable.publicId]
        val time = now()
        TrackerConnectionsTable.update({ TrackerConnectionsTable.id eq row[TrackerConnectionsTable.id] }) {
            seal(it, publicId, credentials)
            it[updatedAt] = time
        }
        Unit
    }

    override fun updateTriggers(
        userId: String,
        connectionId: String,
        sendOnRead: Boolean,
        syncOnOpen: Boolean,
        librarySync: TrackerLibrarySync,
    ): TrackerConnection =
        db.write {
            val id = entity(userId, connectionId)[TrackerConnectionsTable.id]
            val time = now()
            TrackerConnectionsTable.update({ TrackerConnectionsTable.id eq id }) {
                it[TrackerConnectionsTable.sendOnRead] = sendOnRead.bit()
                it[TrackerConnectionsTable.syncOnOpen] = syncOnOpen.bit()
                it[librarySyncHours] = librarySync.hours
                it[updatedAt] = time
            }
            connection(byId(id))
        }

    override fun dueLibrarySyncs(now: Long): List<DueLibrarySync> =
        db.read {
            (TrackerConnectionsTable innerJoin UsersTable)
                .selectAll()
                .where {
                    (TrackerConnectionsTable.librarySyncHours greater 0) and
                        (TrackerConnectionsTable.state eq TrackerConnectionState.CONNECTED.wire) and (UsersTable.disabled eq 0)
                }.orderBy(TrackerConnectionsTable.librarySyncedAt to SortOrder.ASC_NULLS_FIRST, TrackerConnectionsTable.id to SortOrder.ASC)
                .filter { row ->
                    val last = row[TrackerConnectionsTable.librarySyncedAt]
                    last == null || last + TrackerLibrarySync.fromHours(row[TrackerConnectionsTable.librarySyncHours]).periodMillis <= now
                }.map { DueLibrarySync(it[UsersTable.publicId], it[TrackerConnectionsTable.publicId]) }
        }

    override fun markLibrarySynced(
        connectionId: String,
        at: Long,
    ) = db.write {
        TrackerConnectionsTable.update({ TrackerConnectionsTable.publicId eq connectionId }) { it[librarySyncedAt] = at }
        Unit
    }

    override fun markState(
        connectionId: String,
        state: TrackerConnectionState,
    ) = db.write {
        val row = byPublicId(connectionId) ?: return@write
        if (row[TrackerConnectionsTable.state] == state.wire) return@write
        val time = now()
        TrackerConnectionsTable.update({ TrackerConnectionsTable.id eq row[TrackerConnectionsTable.id] }) {
            it[TrackerConnectionsTable.state] = state.wire
            it[updatedAt] = time
        }
        Unit
    }

    override fun delete(
        userId: String,
        connectionId: String,
    ): Boolean =
        db.write {
            val owner = user(userId)
            val row = owned(owner, connectionId) ?: return@write false
            val id = row[TrackerConnectionsTable.id]
            TrackerConnectionsTable.deleteWhere { TrackerConnectionsTable.id eq id }
            // OPDS keys that chose this connection stop sending to it; reconnecting needs a new choice.
            ReadingApiKeyOpdsColumns.removeTracker(owner, row[TrackerConnectionsTable.publicId])
            true
        }

    private fun seal(
        statement: UpdateBuilder<*>,
        publicId: String,
        credentials: TrackerCredentials,
    ) {
        statement[TrackerConnectionsTable.accessToken] = cipher.encrypt(credentials.accessToken, context(publicId, "access"))
        statement[TrackerConnectionsTable.refreshToken] = credentials.refreshToken?.let { cipher.encrypt(it, context(publicId, "refresh")) }
        statement[TrackerConnectionsTable.expiresAt] = credentials.expiresAt
    }

    private fun entity(
        userId: String,
        connectionId: String,
    ): ResultRow = owned(user(userId), connectionId) ?: throw TrackerRuleViolation(TrackerRuleViolation.CONNECTION_NOT_FOUND)

    private fun owned(
        user: Int,
        connectionId: String,
    ): ResultRow? =
        TrackerConnectionsTable
            .selectAll()
            .where { (TrackerConnectionsTable.userId eq user) and (TrackerConnectionsTable.publicId eq connectionId) }
            .singleOrNull()

    private fun byPublicId(connectionId: String): ResultRow? =
        TrackerConnectionsTable.selectAll().where { TrackerConnectionsTable.publicId eq connectionId }.singleOrNull()

    private fun byId(id: Int): ResultRow = TrackerConnectionsTable.selectAll().where { TrackerConnectionsTable.id eq id }.single()

    private fun stored(row: ResultRow): StoredTrackerConnection {
        val publicId = row[TrackerConnectionsTable.publicId]
        return StoredTrackerConnection(
            connection(row),
            TrackerCredentials(
                cipher.decrypt(row[TrackerConnectionsTable.accessToken], context(publicId, "access")),
                row[TrackerConnectionsTable.refreshToken]?.let { cipher.decrypt(it, context(publicId, "refresh")) },
                row[TrackerConnectionsTable.expiresAt],
            ),
        )
    }

    private fun connection(row: ResultRow) =
        TrackerConnection(
            row[TrackerConnectionsTable.publicId],
            row[TrackerConnectionsTable.provider],
            row[TrackerConnectionsTable.accountId],
            row[TrackerConnectionsTable.accountName],
            TrackerConnectionState.fromWire(row[TrackerConnectionsTable.state]),
            row[TrackerConnectionsTable.sendOnRead] == 1,
            row[TrackerConnectionsTable.syncOnOpen] == 1,
            TrackerLibrarySync.fromHours(row[TrackerConnectionsTable.librarySyncHours]),
            row[TrackerConnectionsTable.librarySyncedAt],
            row[TrackerConnectionsTable.createdAt],
            row[TrackerConnectionsTable.updatedAt],
        )

    private fun context(
        connectionId: String,
        part: String,
    ) = "tracker-connection:$connectionId:$part"

    private fun user(publicId: String): Int =
        UsersTable
            .selectAll()
            .where { UsersTable.publicId eq publicId }
            .singleOrNull()
            ?.get(UsersTable.id) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)

    private companion object {
        const val MAX_NAME = 256
    }
}
