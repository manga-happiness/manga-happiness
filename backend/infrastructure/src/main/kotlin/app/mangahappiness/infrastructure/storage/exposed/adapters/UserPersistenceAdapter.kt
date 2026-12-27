package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.LanguagePreference
import app.mangahappiness.application.models.ReadingApiKeyOwner
import app.mangahappiness.application.models.UserCredentials
import app.mangahappiness.application.models.UserSession
import app.mangahappiness.application.models.UserUpdate
import app.mangahappiness.application.stores.LanguagePreferenceStore
import app.mangahappiness.application.stores.NsfwPreferenceStore
import app.mangahappiness.application.stores.ReadingApiKeyStore
import app.mangahappiness.application.stores.UserSessionStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.apikey.OpdsKeyOptions
import app.mangahappiness.domain.models.apikey.ReadingApiKey
import app.mangahappiness.domain.models.apikey.ReadingApiKeyScope
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.KnownDevicesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ReadingApiKeysTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserSessionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.lowerCase
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Users, their sessions, their reading API keys and their language preference. Every write
 * reserves the single business writer first, so checks over all users and the write that follows
 * them are atomic, and a key is never issued to a user disabled or removed concurrently.
 */
internal class UserPersistenceAdapter(
    private val db: BusinessDatabase,
) : UserStore,
    UserSessionStore,
    ReadingApiKeyStore,
    LanguagePreferenceStore,
    NsfwPreferenceStore {
    override fun hasUsers(): Boolean = db.read { UsersTable.selectAll().count() > 0 }

    override fun createFirst(
        user: User,
        passwordHash: String,
    ): Boolean =
        db.write {
            if (UsersTable.selectAll().count() > 0) return@write false
            insert(user, passwordHash)
            true
        }

    override fun create(
        user: User,
        passwordHash: String,
    ) = db.write {
        if (byUsernameKey(user.username.key) != null) throw AccountFailure(AccountFailure.USERNAME_TAKEN)
        insert(user, passwordHash)
    }

    override fun user(id: String): User? = db.read { byPublicId(id)?.let(::model) }

    override fun users(): List<User> = db.read { allUsers() }

    override fun credentials(username: Username): UserCredentials? =
        db.read { byUsernameKey(username.key)?.let { UserCredentials(model(it), it[UsersTable.passwordHash]) } }

    override fun passwordHash(id: String): String? = db.read { byPublicId(id)?.get(UsersTable.passwordHash) }

    override fun update(
        id: String,
        change: (target: User, users: List<User>) -> UserUpdate,
    ): User =
        db.write {
            val row = byPublicId(id) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)
            val current = model(row)
            val update = change(current, allUsers())
            val user = update.user
            require(user.id == id && user.username == current.username) { "A user update cannot change identity" }
            val key = row[UsersTable.id]
            UsersTable.update({ UsersTable.id eq key }) {
                it[role] = user.role.wire
                it[disabled] = user.disabled.bit()
                it[updatedAt] = user.updatedAt
                it[passwordChangedAt] = user.passwordChangedAt
                update.passwordHash?.let { hash -> it[passwordHash] = hash }
            }
            if (update.revokeSessions) deleteSessions(key, update.keepSession.orEmpty())
            if (update.removeReadingKeys) ReadingApiKeysTable.deleteWhere { ReadingApiKeysTable.userId eq key }
            if (update.forgetDevices) KnownDevicesTable.deleteWhere { KnownDevicesTable.userId eq key }
            user
        }

    override fun remove(
        id: String,
        check: (target: User, users: List<User>) -> Unit,
    ) = db.write {
        val row = byPublicId(id) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)
        check(model(row), allUsers())
        val key = row[UsersTable.id]
        deleteSessions(key, "")
        ReadingApiKeysTable.deleteWhere { ReadingApiKeysTable.userId eq key }
        UsersTable.deleteWhere { UsersTable.id eq key }
        Unit
    }

    override fun open(
        tokenHash: String,
        publicId: String,
        userId: String,
        now: Long,
        expiresAt: Long,
        absoluteExpiresAt: Long,
        userAgent: String?,
        clientAddress: String?,
    ) = db.write {
        val user = byPublicId(userId) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)
        UserSessionsTable.insert {
            it[UserSessionsTable.tokenHash] = tokenHash
            it[UserSessionsTable.publicId] = publicId
            it[UserSessionsTable.userId] = user[UsersTable.id]
            it[createdAt] = now
            it[lastUsedAt] = now
            it[UserSessionsTable.expiresAt] = expiresAt
            it[UserSessionsTable.absoluteExpiresAt] = absoluteExpiresAt
            it[UserSessionsTable.userAgent] = userAgent
            it[UserSessionsTable.clientAddress] = clientAddress
        }
        Unit
    }

    override fun session(tokenHash: String): UserSession? =
        db.read {
            val session =
                UserSessionsTable.selectAll().where { UserSessionsTable.tokenHash eq tokenHash }.singleOrNull() ?: return@read null
            val user =
                UsersTable.selectAll().where { UsersTable.id eq session[UserSessionsTable.userId] }.singleOrNull() ?: return@read null
            session(session, model(user))
        }

    override fun touch(
        tokenHash: String,
        lastUsedAt: Long,
        expiresAt: Long,
        clientAddress: String?,
    ) = db.write {
        UserSessionsTable.update({ UserSessionsTable.tokenHash eq tokenHash }) {
            it[UserSessionsTable.lastUsedAt] = lastUsedAt
            it[UserSessionsTable.expiresAt] = expiresAt
            if (clientAddress != null) it[UserSessionsTable.clientAddress] = clientAddress
        }
        Unit
    }

    override fun close(tokenHash: String) =
        db.write {
            UserSessionsTable.deleteWhere { UserSessionsTable.tokenHash eq tokenHash }
            Unit
        }

    override fun sessions(userId: String): List<UserSession> =
        db.read {
            val row = byPublicId(userId) ?: return@read emptyList()
            val user = model(row)
            UserSessionsTable
                .selectAll()
                .where { UserSessionsTable.userId eq row[UsersTable.id] }
                .orderBy(UserSessionsTable.lastUsedAt to SortOrder.DESC, UserSessionsTable.id to SortOrder.DESC)
                .map { session(it, user) }
        }

    override fun closeOwned(
        userId: String,
        publicId: String,
    ): Boolean =
        db.write {
            val key = byPublicId(userId)?.get(UsersTable.id) ?: return@write false
            UserSessionsTable.deleteWhere { (UserSessionsTable.userId eq key) and (UserSessionsTable.publicId eq publicId) } > 0
        }

    override fun closeOthers(
        userId: String,
        keep: String,
    ) = db.write {
        val key = byPublicId(userId)?.get(UsersTable.id) ?: return@write
        deleteSessions(key, keep)
        Unit
    }

    override fun purgeExpired(now: Long) =
        db.write {
            UserSessionsTable.deleteWhere { (expiresAt lessEq now) or (absoluteExpiresAt lessEq now) }
            Unit
        }

    override fun issue(
        key: ReadingApiKey,
        secretHash: String,
    ) = db.write {
        val owner = byPublicId(key.ownerId)?.takeIf { it[UsersTable.disabled] == 0 } ?: throw AccountFailure(AccountFailure.UNAUTHENTICATED)
        ReadingApiKeysTable.insert {
            it[keyId] = key.id
            it[userId] = owner[UsersTable.id]
            it[name] = key.name
            it[ReadingApiKeysTable.secretHash] = secretHash
            it[createdAt] = key.createdAt
            it[scopes] = encodeScopes(key.scopes)
            ReadingApiKeyOpdsColumns.write(it, key.opds)
        }
        Unit
    }

    override fun keys(userId: String): List<ReadingApiKey> =
        db.read {
            val owner = byPublicId(userId) ?: return@read emptyList()
            ReadingApiKeysTable
                .selectAll()
                .where { ReadingApiKeysTable.userId eq owner[UsersTable.id] }
                .orderBy(ReadingApiKeysTable.createdAt to SortOrder.ASC, ReadingApiKeysTable.id to SortOrder.ASC)
                .map { key(it, owner[UsersTable.publicId]) }
        }

    override fun setScope(
        userId: String,
        keyId: String,
        scope: ReadingApiKeyScope,
        enabled: Boolean,
    ): ReadingApiKey? =
        db.write {
            val owner = byPublicId(userId)?.takeIf { it[UsersTable.disabled] == 0 } ?: return@write null
            val row =
                ReadingApiKeysTable
                    .selectAll()
                    .where { (ReadingApiKeysTable.keyId eq keyId) and (ReadingApiKeysTable.userId eq owner[UsersTable.id]) }
                    .singleOrNull() ?: return@write null
            val key = key(row, userId)
            val scopes = if (enabled) key.scopes + scope else key.scopes - scope
            if (scopes == key.scopes) return@write key
            ReadingApiKeysTable.update({ ReadingApiKeysTable.id eq row[ReadingApiKeysTable.id] }) {
                it[ReadingApiKeysTable.scopes] = encodeScopes(scopes)
            }
            key.copy(scopes = scopes)
        }

    override fun saveOpds(
        userId: String,
        keyId: String,
        options: OpdsKeyOptions,
    ): ReadingApiKey? =
        db.write {
            val owner = byPublicId(userId)?.takeIf { it[UsersTable.disabled] == 0 } ?: return@write null
            val row =
                ReadingApiKeysTable
                    .selectAll()
                    .where { (ReadingApiKeysTable.keyId eq keyId) and (ReadingApiKeysTable.userId eq owner[UsersTable.id]) }
                    .singleOrNull() ?: return@write null
            val key = key(row, userId)
            if (key.opds == options) return@write key
            ReadingApiKeysTable.update({ ReadingApiKeysTable.id eq row[ReadingApiKeysTable.id] }) {
                ReadingApiKeyOpdsColumns.write(it, options)
            }
            key.copy(opds = options)
        }

    override fun revoke(
        userId: String,
        keyId: String,
    ): Boolean =
        db.write {
            val owner = byPublicId(userId) ?: return@write false
            ReadingApiKeysTable.deleteWhere {
                (ReadingApiKeysTable.keyId eq keyId) and (ReadingApiKeysTable.userId eq owner[UsersTable.id])
            } == 1
        }

    override fun owner(secretHash: String): ReadingApiKeyOwner? =
        db.read {
            val row =
                ReadingApiKeysTable.selectAll().where { ReadingApiKeysTable.secretHash eq secretHash }.singleOrNull() ?: return@read null
            val owner = UsersTable.selectAll().where { UsersTable.id eq row[ReadingApiKeysTable.userId] }.singleOrNull() ?: return@read null
            ReadingApiKeyOwner(key(row, owner[UsersTable.publicId]), model(owner))
        }

    override fun language(userId: String): LanguagePreference =
        db.read { LanguagePreference(byPublicId(userId)?.get(UsersTable.language) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)) }

    override fun saveLanguage(
        userId: String,
        preference: LanguagePreference,
    ) = db.write {
        val changed = UsersTable.update({ UsersTable.publicId eq userId }) { it[language] = preference.language }
        if (changed == 0) throw AccountFailure(AccountFailure.USER_NOT_FOUND)
    }

    override fun hideNsfwOpds(userId: String): Boolean =
        db.read { byPublicId(userId)?.get(UsersTable.hideNsfwOpds) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND) }

    override fun saveHideNsfwOpds(
        userId: String,
        hide: Boolean,
    ) = db.write {
        val changed = UsersTable.update({ UsersTable.publicId eq userId }) { it[hideNsfwOpds] = hide }
        if (changed == 0) throw AccountFailure(AccountFailure.USER_NOT_FOUND)
    }

    private fun session(
        row: ResultRow,
        user: User,
    ) = UserSession(
        row[UserSessionsTable.tokenHash],
        row[UserSessionsTable.publicId],
        user,
        row[UserSessionsTable.createdAt],
        row[UserSessionsTable.lastUsedAt],
        row[UserSessionsTable.expiresAt],
        row[UserSessionsTable.absoluteExpiresAt],
        row[UserSessionsTable.userAgent],
        row[UserSessionsTable.clientAddress],
    )

    private fun byPublicId(id: String): ResultRow? = UsersTable.selectAll().where { UsersTable.publicId eq id }.singleOrNull()

    private fun byUsernameKey(key: String): ResultRow? =
        UsersTable.selectAll().where { UsersTable.username.lowerCase() eq key }.singleOrNull()

    private fun allUsers(): List<User> = UsersTable.selectAll().orderBy(UsersTable.id to SortOrder.ASC).map(::model)

    private fun deleteSessions(
        userId: Int,
        keep: String,
    ) = UserSessionsTable.deleteWhere { (UserSessionsTable.userId eq userId) and (tokenHash neq keep) }

    private fun insert(
        user: User,
        passwordHash: String,
    ) {
        UsersTable.insert {
            it[publicId] = user.id
            it[username] = user.username.value
            it[UsersTable.passwordHash] = passwordHash
            it[role] = user.role.wire
            it[disabled] = user.disabled.bit()
            it[language] = "auto"
            it[hideNsfwOpds] = true
            it[createdAt] = user.createdAt
            it[updatedAt] = user.updatedAt
            it[passwordChangedAt] = user.passwordChangedAt
        }
    }

    private fun key(
        row: ResultRow,
        ownerId: String,
    ) = ReadingApiKey(
        row[ReadingApiKeysTable.keyId],
        ownerId,
        row[ReadingApiKeysTable.name],
        row[ReadingApiKeysTable.createdAt],
        Json.decodeFromString<List<String>>(row[ReadingApiKeysTable.scopes]).map(ReadingApiKeyScope::fromWire).toSet(),
        ReadingApiKeyOpdsColumns.read(row),
    )

    private fun encodeScopes(scopes: Set<ReadingApiKeyScope>): String = Json.encodeToString(scopes.map { it.wire }.sorted())

    private fun model(row: ResultRow) =
        User(
            row[UsersTable.publicId],
            Username.parse(row[UsersTable.username]),
            UserRole.fromWire(row[UsersTable.role]),
            row[UsersTable.disabled] == 1,
            row[UsersTable.createdAt],
            row[UsersTable.updatedAt],
            row[UsersTable.passwordChangedAt],
        )
}
