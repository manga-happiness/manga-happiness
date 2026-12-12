package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.OpdsSettingsStore
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.OpdsSettingsTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert

internal class OpdsSettingsPersistenceAdapter(
    private val db: BusinessDatabase,
) : OpdsSettingsStore {
    override fun opdsAllowed(): Boolean =
        db.read {
            OpdsSettingsTable
                .selectAll()
                .where { OpdsSettingsTable.id eq 1 }
                .singleOrNull()
                ?.get(OpdsSettingsTable.allowed)
                ?: true
        }

    override fun saveOpdsAllowed(allowed: Boolean) =
        db.write {
            OpdsSettingsTable.upsert {
                it[id] = 1
                it[OpdsSettingsTable.allowed] = allowed
            }
            Unit
        }
}
