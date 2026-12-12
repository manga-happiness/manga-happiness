package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.TrackerClient
import app.mangahappiness.application.stores.TrackerClientStore
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerClientsTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** OAuth clients of the providers, both values encrypted and bound to their provider. */
internal class TrackerClientPersistenceAdapter(
    private val db: BusinessDatabase,
    private val cipher: SecretCipher,
    private val now: () -> Long = System::currentTimeMillis,
) : TrackerClientStore {
    override fun client(provider: String): TrackerClient? =
        db.read {
            find(provider)?.let { row ->
                TrackerClient(
                    cipher.decrypt(row[TrackerClientsTable.clientId], context(provider, "id")),
                    row[TrackerClientsTable.clientSecret]?.let { cipher.decrypt(it, context(provider, "secret")) },
                )
            }
        }

    override fun save(
        provider: String,
        clientId: String,
        clientSecret: String?,
        keepSecret: Boolean,
    ) = db.write {
        val existing = find(provider)
        val sealedId = cipher.encrypt(clientId, context(provider, "id"))
        val sealedSecret = if (keepSecret) null else clientSecret?.let { cipher.encrypt(it, context(provider, "secret")) }
        val time = now()
        if (existing == null) {
            TrackerClientsTable.insert {
                it[TrackerClientsTable.provider] = provider
                it[TrackerClientsTable.clientId] = sealedId
                it[TrackerClientsTable.clientSecret] = sealedSecret
                it[updatedAt] = time
            }
        } else {
            TrackerClientsTable.update({ TrackerClientsTable.id eq existing[TrackerClientsTable.id] }) {
                it[TrackerClientsTable.clientId] = sealedId
                if (!keepSecret) it[TrackerClientsTable.clientSecret] = sealedSecret
                it[updatedAt] = time
            }
        }
        Unit
    }

    override fun delete(provider: String): Boolean =
        db.write {
            val row = find(provider) ?: return@write false
            val id = row[TrackerClientsTable.id]
            TrackerClientsTable.deleteWhere { TrackerClientsTable.id eq id }
            true
        }

    private fun find(provider: String): ResultRow? =
        TrackerClientsTable.selectAll().where { TrackerClientsTable.provider eq provider }.singleOrNull()

    private fun context(
        provider: String,
        part: String,
    ) = "tracker-client:$provider:$part"
}
