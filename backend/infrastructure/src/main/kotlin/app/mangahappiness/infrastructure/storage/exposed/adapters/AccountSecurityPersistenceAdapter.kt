package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.SecondFactorState
import app.mangahappiness.application.stores.KnownDeviceStore
import app.mangahappiness.application.stores.SecondFactorStore
import app.mangahappiness.domain.services.SecondFactorBusinessService
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.KnownDevicesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserRecoveryCodesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserSessionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Known devices and the second factor of accounts. The TOTP secret is a reversible secret sealed by
 * [cipher] to its account ([context], the label backups use too); recovery codes and device tokens
 * are only SHA-256 hashes. Accepting a code or a recovery code is a conditional update, so two
 * requests never accept the same one.
 */
internal class AccountSecurityPersistenceAdapter(
    private val db: BusinessDatabase,
    private val cipher: SecretCipher,
) : KnownDeviceStore,
    SecondFactorStore {
    override fun known(
        deviceHash: String,
        userId: String,
        since: Long,
    ): Boolean =
        db.read {
            val key = userKey(userId) ?: return@read false
            KnownDevicesTable
                .selectAll()
                .where {
                    (KnownDevicesTable.deviceHash eq deviceHash) and (KnownDevicesTable.userId eq key) and
                        (KnownDevicesTable.lastUsedAt greaterEq since)
                }.any()
        }

    override fun remember(
        deviceHash: String,
        userId: String,
        now: Long,
        limit: Int,
    ) = db.write {
        val key = userKey(userId) ?: return@write
        val renewed =
            KnownDevicesTable.update({ (KnownDevicesTable.deviceHash eq deviceHash) and (KnownDevicesTable.userId eq key) }) {
                it[lastUsedAt] = now
            }
        if (renewed == 0) {
            KnownDevicesTable.insert {
                it[KnownDevicesTable.deviceHash] = deviceHash
                it[KnownDevicesTable.userId] = key
                it[createdAt] = now
                it[lastUsedAt] = now
            }
        }
        val surplus =
            KnownDevicesTable
                .selectAll()
                .where { KnownDevicesTable.userId eq key }
                .orderBy(KnownDevicesTable.lastUsedAt to SortOrder.DESC, KnownDevicesTable.id to SortOrder.DESC)
                .drop(limit)
                .map { it[KnownDevicesTable.id] }
        surplus.forEach { id -> KnownDevicesTable.deleteWhere { KnownDevicesTable.id eq id } }
    }

    override fun forget(userId: String) =
        db.write {
            val key = userKey(userId) ?: return@write
            KnownDevicesTable.deleteWhere { KnownDevicesTable.userId eq key }
            Unit
        }

    override fun secondFactor(userId: String): SecondFactorState? =
        db.read {
            val row = UsersTable.selectAll().where { UsersTable.publicId eq userId }.singleOrNull() ?: return@read null
            val sealed = row[UsersTable.secondFactorSecret] ?: return@read null
            val startedAt = row[UsersTable.secondFactorStartedAt] ?: return@read null
            SecondFactorState(
                SecondFactorBusinessService.fromBase32(cipher.decrypt(sealed, context(userId))),
                startedAt,
                row[UsersTable.secondFactorConfirmedAt],
                row[UsersTable.secondFactorLastStep],
            )
        }

    override fun activeUsers(): Set<String> =
        db.read {
            UsersTable
                .selectAll()
                .where { UsersTable.secondFactorConfirmedAt.isNotNull() and UsersTable.secondFactorSecret.isNotNull() }
                .map { it[UsersTable.publicId] }
                .toSet()
        }

    override fun startSetup(
        userId: String,
        secret: ByteArray,
        now: Long,
    ): Boolean =
        db.write {
            UsersTable.update({ (UsersTable.publicId eq userId) and UsersTable.secondFactorConfirmedAt.isNull() }) {
                it[secondFactorSecret] = cipher.encrypt(SecondFactorBusinessService.base32(secret), context(userId))
                it[secondFactorStartedAt] = now
                it[secondFactorLastStep] = null
            } == 1
        }

    override fun confirm(
        userId: String,
        startedAt: Long,
        step: Long,
        now: Long,
        recoveryCodeHashes: List<String>,
    ): Boolean =
        db.write {
            val key = userKey(userId) ?: return@write false
            val confirmed =
                UsersTable.update({
                    (UsersTable.id eq key) and UsersTable.secondFactorConfirmedAt.isNull() and
                        (UsersTable.secondFactorStartedAt eq startedAt)
                }) {
                    it[secondFactorConfirmedAt] = now
                    it[secondFactorLastStep] = step
                }
            if (confirmed != 1) return@write false
            replaceCodes(key, recoveryCodeHashes)
            true
        }

    override fun acceptStep(
        userId: String,
        step: Long,
    ): Boolean =
        db.write {
            UsersTable.update({
                (UsersTable.publicId eq userId) and UsersTable.secondFactorConfirmedAt.isNotNull() and
                    (UsersTable.secondFactorLastStep.isNull() or (UsersTable.secondFactorLastStep less step))
            }) {
                it[secondFactorLastStep] = step
            } == 1
        }

    override fun useRecoveryCode(
        userId: String,
        codeHash: String,
        now: Long,
    ): Boolean =
        db.write {
            val key = activeKey(userId) ?: return@write false
            UserRecoveryCodesTable.update({
                (UserRecoveryCodesTable.userId eq key) and (UserRecoveryCodesTable.codeHash eq codeHash) and
                    UserRecoveryCodesTable.usedAt.isNull()
            }) {
                it[usedAt] = now
            } == 1
        }

    override fun unusedRecoveryCodes(userId: String): Int =
        db.read {
            val key = userKey(userId) ?: return@read 0
            UserRecoveryCodesTable
                .selectAll()
                .where { (UserRecoveryCodesTable.userId eq key) and UserRecoveryCodesTable.usedAt.isNull() }
                .count()
                .toInt()
        }

    override fun replaceRecoveryCodes(
        userId: String,
        codeHashes: List<String>,
    ) = db.write {
        val key = activeKey(userId) ?: return@write
        replaceCodes(key, codeHashes)
    }

    override fun remove(
        userId: String,
        revokeAccess: Boolean,
    ) = db.write {
        val key = userKey(userId) ?: return@write
        UsersTable.update({ UsersTable.id eq key }) {
            it[secondFactorSecret] = null
            it[secondFactorStartedAt] = null
            it[secondFactorConfirmedAt] = null
            it[secondFactorLastStep] = null
        }
        UserRecoveryCodesTable.deleteWhere { UserRecoveryCodesTable.userId eq key }
        if (revokeAccess) {
            UserSessionsTable.deleteWhere { UserSessionsTable.userId eq key }
            KnownDevicesTable.deleteWhere { KnownDevicesTable.userId eq key }
        }
        Unit
    }

    private fun replaceCodes(
        key: Int,
        codeHashes: List<String>,
    ) {
        UserRecoveryCodesTable.deleteWhere { UserRecoveryCodesTable.userId eq key }
        codeHashes.forEach { hash ->
            UserRecoveryCodesTable.insert {
                it[userId] = key
                it[codeHash] = hash
            }
        }
    }

    private fun userKey(userId: String): Int? =
        UsersTable
            .selectAll()
            .where { UsersTable.publicId eq userId }
            .singleOrNull()
            ?.get(UsersTable.id)

    private fun activeKey(userId: String): Int? =
        UsersTable
            .selectAll()
            .where { (UsersTable.publicId eq userId) and UsersTable.secondFactorConfirmedAt.isNotNull() }
            .singleOrNull()
            ?.get(UsersTable.id)

    /** The authenticated data that binds a secret to its account; backups label it the same way. */
    private fun context(userId: String) = "user:$userId:second-factor"
}
