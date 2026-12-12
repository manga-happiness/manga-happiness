package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.BackupFailureRecord
import app.mangahappiness.application.stores.BackupSettingsStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.BackupSettingsTable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateStatement
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** The single backup settings row; the password is encrypted and bound to `backup:password`. */
internal class BackupSettingsPersistenceAdapter(
    private val db: BusinessDatabase,
    private val cipher: SecretCipher,
) : BackupSettingsStore {
    private fun row(): ResultRow = BackupSettingsTable.selectAll().where { BackupSettingsTable.id eq 1 }.single()

    override fun settings(): BackupSettings =
        db.read {
            val row = row()
            BackupSettings(
                groups =
                    Json
                        .decodeFromString(GROUPS, row[BackupSettingsTable.groupsJson])
                        .mapNotNullTo(mutableSetOf(), BackupGroup::fromId),
                intervalHours = row[BackupSettingsTable.intervalHours],
                usePassword = row[BackupSettingsTable.usePassword] == 1,
                enabled = row[BackupSettingsTable.enabled] == 1,
                disabledReason = row[BackupSettingsTable.disabledReason],
                retention = row[BackupSettingsTable.retention],
                lastRunAt = row[BackupSettingsTable.lastRunAt],
            )
        }

    override fun saveSettings(value: BackupSettings): BackupSettings {
        write {
            it[BackupSettingsTable.groupsJson] =
                Json.encodeToString(GROUPS, BackupGroup.entries.filter(value.groups::contains).map { g -> g.id })
            it[BackupSettingsTable.intervalHours] = value.intervalHours
            it[BackupSettingsTable.usePassword] = if (value.usePassword) 1 else 0
            it[BackupSettingsTable.enabled] = if (value.enabled) 1 else 0
            it[BackupSettingsTable.disabledReason] = value.disabledReason
            it[BackupSettingsTable.retention] = value.retention
        }
        return settings()
    }

    override fun passwordSet(): Boolean = db.read { row()[BackupSettingsTable.passwordSecret] != null }

    override fun password(): String? = db.read { row()[BackupSettingsTable.passwordSecret] }?.let { cipher.decrypt(it, CONTEXT) }

    override fun savePassword(password: String?) {
        val sealed = password?.let { cipher.encrypt(it, CONTEXT) }
        write { it[BackupSettingsTable.passwordSecret] = sealed }
    }

    override fun markRun(at: Long) {
        write { it[BackupSettingsTable.lastRunAt] = at }
    }

    override fun disable(reason: String) {
        write {
            it[BackupSettingsTable.enabled] = 0
            it[BackupSettingsTable.disabledReason] = reason
        }
    }

    override fun recordOutcome(
        code: String?,
        at: Long,
    ) {
        write {
            it[BackupSettingsTable.lastFailureCode] = code
            it[BackupSettingsTable.lastFailureAt] = code?.let { at }
        }
    }

    override fun lastFailure(): BackupFailureRecord? =
        db.read {
            val row = row()
            row[BackupSettingsTable.lastFailureCode]?.let { BackupFailureRecord(it, checkNotNull(row[BackupSettingsTable.lastFailureAt])) }
        }

    private fun write(change: (UpdateStatement) -> Unit) =
        db.write {
            row()
            BackupSettingsTable.update({ BackupSettingsTable.id eq 1 }) { change(it) }
        }

    companion object {
        /** The AAD label of the backup password. */
        const val CONTEXT = "backup:password"
        private val GROUPS = ListSerializer(String.serializer())
    }
}
