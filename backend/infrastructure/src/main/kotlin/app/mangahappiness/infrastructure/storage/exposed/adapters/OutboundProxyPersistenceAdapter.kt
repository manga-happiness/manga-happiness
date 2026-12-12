package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.OutboundProxyEdit
import app.mangahappiness.application.models.OutboundProxyList
import app.mangahappiness.application.models.ProxyCredentialEdit
import app.mangahappiness.application.models.ProxyCredentials
import app.mangahappiness.application.models.SourceProxyEdit
import app.mangahappiness.application.stores.OutboundProxyStore
import app.mangahappiness.domain.models.proxies.OutboundProxy
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.domain.models.proxies.SourceProxyConfiguration
import app.mangahappiness.domain.models.proxies.SourceProxyMode
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.OutboundProxiesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.OutboundProxyCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ProxySettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceProxyModesTable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.security.SecureRandom
import java.util.UUID

internal class OutboundProxyPersistenceAdapter(
    private val db: BusinessDatabase,
    private val cipher: SecretCipher,
    private val events: QueueEventWriter,
) : OutboundProxyStore {
    private val proxies = OutboundProxiesTable
    private val categories = OutboundProxyCategoriesTable
    private val settings = ProxySettingsTable
    private val modes = SourceProxyModesTable
    private val random = SecureRandom()

    override fun <T> read(block: () -> T): T = db.read(block)

    override fun <T> write(block: () -> T): T = db.write(block)

    override fun recordPlanChange() = events.append("network-plan-changed", null)

    override fun list(): OutboundProxyList =
        db.read {
            val revision = settings.selectAll().single()[settings.listRevision]
            val coverage =
                categories.selectAll().groupBy(
                    { it[categories.proxyId] },
                    { ProxyCategory.valueOf(it[categories.category]) },
                )
            val ordered =
                proxies.selectAll().orderBy(proxies.position to SortOrder.ASC).map { row ->
                    val hasCredential = row[proxies.credential] != null
                    OutboundProxy(
                        row[proxies.stableKey],
                        row[proxies.name],
                        row[proxies.enabled],
                        ProxyEndpoint(row[proxies.host], row[proxies.port]),
                        if (row[proxies.allCategories]) {
                            ProxyCoverage.All
                        } else {
                            ProxyCoverage.Selected(coverage.getValue(row[proxies.id]).toSet())
                        },
                        hasCredential,
                        row[proxies.revision],
                        credentialMissing = row[proxies.credentialExpected] && !hasCredential,
                    )
                }
            OutboundProxyList(revision, ordered)
        }

    override fun replaceList(
        expectedRevision: Long,
        entries: List<OutboundProxyEdit>,
    ): Boolean =
        db.write {
            val updated =
                settings.update({ (settings.id eq 1) and (settings.listRevision eq expectedRevision) }) {
                    it[listRevision] = Math.incrementExact(expectedRevision)
                }
            if (updated == 0) return@write false
            val existing = proxies.selectAll().associateBy { it[proxies.stableKey] }
            val retained = entries.mapNotNull { it.id }
            require(retained.size == retained.toSet().size && retained.all(existing::containsKey))
            for ((id, row) in existing) {
                if (id in retained) {
                    proxies.update({ proxies.stableKey eq id }) { it[proxies.position] = -row[proxies.position] - 1 }
                } else {
                    proxies.deleteWhere { proxies.stableKey eq id }
                }
            }
            entries.forEachIndexed { position, edit -> saveProxy(position, edit, edit.id?.let(existing::getValue)) }
            true
        }

    override fun sourceModes(): Map<String, SourceProxyConfiguration> =
        db.read {
            modes.selectAll().associate { row ->
                val endpoint = row[modes.host]?.let { ProxyEndpoint(it, requireNotNull(row[modes.port])) }
                val hasCredential = row[modes.credential] != null
                row[modes.sourceId] to
                    SourceProxyConfiguration(
                        SourceProxyMode.valueOf(row[modes.mode]),
                        endpoint,
                        hasCredential,
                        row[modes.revision],
                        credentialMissing = row[modes.credentialExpected] && !hasCredential,
                    )
            }
        }

    override fun saveSourceMode(
        sourceId: String,
        expectedRevision: Long?,
        edit: SourceProxyEdit,
    ): Boolean {
        if (edit.mode == SourceProxyMode.INHERIT) return removeSourceMode(sourceId, expectedRevision)
        return db.write {
            val source = SourceInstallationsTable
            if (source.selectAll().where { source.sourceId eq sourceId }.empty()) return@write false
            val previous = sourceRow(sourceId)
            if (previous?.get(modes.revision) != expectedRevision) return@write false
            val credentialEdit = if (edit.mode == SourceProxyMode.DISABLED) ProxyCredentialEdit.Remove else edit.credentials
            val credential = updateCredential("source_proxy_modes:$sourceId", previous?.get(modes.credential), credentialEdit)
            val endpoint = edit.endpoint
            val changed =
                previous?.get(modes.host) != endpoint?.host ||
                    previous?.get(modes.port) != endpoint?.port ||
                    previous?.get(modes.credential) != credential ||
                    previous?.get(modes.mode) != edit.mode.name
            val revision = nextRevision(expectedRevision, changed)
            val expected = credentialExpected(previous?.get(modes.credentialExpected), credentialEdit)
            if (expectedRevision == null) {
                modes.insert {
                    it[modes.sourceId] = sourceId
                    writeSource(it, edit, credential, expected, revision)
                }
                true
            } else {
                modes.update({ (modes.sourceId eq sourceId) and (modes.revision eq expectedRevision) }) {
                    writeSource(it, edit, credential, expected, revision)
                } == 1
            }
        }
    }

    override fun removeSourceMode(
        sourceId: String,
        expectedRevision: Long?,
    ): Boolean =
        db.write {
            if (expectedRevision == null) {
                sourceRow(sourceId) == null
            } else {
                modes.deleteWhere { (modes.sourceId eq sourceId) and (modes.revision eq expectedRevision) } == 1
            }
        }

    override fun listCredentials(proxyId: String): ProxyCredentials? =
        db.read {
            proxies
                .select(proxies.credential)
                .where { proxies.stableKey eq proxyId }
                .singleOrNull()
                ?.get(proxies.credential)
                ?.let { decrypt("outbound_proxies:$proxyId", it) }
        }

    override fun sourceCredentials(sourceId: String): ProxyCredentials? =
        db.read { sourceRow(sourceId)?.get(modes.credential)?.let { decrypt("source_proxy_modes:$sourceId", it) } }

    private fun saveProxy(
        position: Int,
        edit: OutboundProxyEdit,
        previous: ResultRow?,
    ) {
        val key = edit.id ?: UUID.randomUUID().toString()
        val credential = updateCredential("outbound_proxies:$key", previous?.get(proxies.credential), edit.credentials)
        val changed =
            previous == null ||
                previous[proxies.host] != edit.endpoint.host ||
                previous[proxies.port] != edit.endpoint.port ||
                previous[proxies.credential] != credential
        val revision = nextRevision(previous?.get(proxies.revision), changed)
        val expected = credentialExpected(previous?.get(proxies.credentialExpected), edit.credentials)
        val id =
            if (previous == null) {
                proxies.insert {
                    it[proxies.stableKey] = key
                    writeProxy(it, position, edit, credential, expected, revision)
                }[proxies.id]
            } else {
                val existingId = previous[proxies.id]
                proxies.update({ proxies.id eq existingId }) { writeProxy(it, position, edit, credential, expected, revision) }
                categories.deleteWhere { categories.proxyId eq existingId }
                existingId
            }
        val selected = edit.coverage as? ProxyCoverage.Selected ?: return
        categories.batchInsert(selected.categories, shouldReturnGeneratedValues = false) {
            this[categories.proxyId] = id
            this[categories.category] = it.name
        }
    }

    private fun writeProxy(
        row: UpdateBuilder<*>,
        position: Int,
        edit: OutboundProxyEdit,
        credential: String?,
        credentialExpected: Boolean,
        revision: Long,
    ) {
        row[proxies.position] = position
        row[proxies.name] = edit.name
        row[proxies.enabled] = edit.enabled
        row[proxies.host] = edit.endpoint.host
        row[proxies.port] = edit.endpoint.port
        row[proxies.allCategories] = edit.coverage == ProxyCoverage.All
        row[proxies.credential] = credential
        row[proxies.credentialExpected] = credentialExpected
        row[proxies.revision] = revision
    }

    private fun writeSource(
        row: UpdateBuilder<*>,
        edit: SourceProxyEdit,
        credential: String?,
        credentialExpected: Boolean,
        revision: Long,
    ) {
        row[modes.mode] = edit.mode.name
        row[modes.host] = edit.endpoint?.host
        row[modes.port] = edit.endpoint?.port
        row[modes.credential] = credential
        row[modes.credentialExpected] = credentialExpected
        row[modes.revision] = revision
    }

    private fun sourceRow(sourceId: String): ResultRow? = modes.selectAll().where { modes.sourceId eq sourceId }.singleOrNull()

    private fun nextRevision(
        revision: Long?,
        changed: Boolean,
    ): Long =
        when {
            // A removed override must get a different route even when the runner stayed stopped.
            revision == null -> random.nextLong(1, 1L shl 61)

            changed -> Math.incrementExact(revision)

            else -> revision
        }

    private fun credentialExpected(
        previous: Boolean?,
        edit: ProxyCredentialEdit,
    ): Boolean =
        when (edit) {
            ProxyCredentialEdit.Keep -> previous == true
            ProxyCredentialEdit.Remove -> false
            is ProxyCredentialEdit.Set -> true
        }

    private fun updateCredential(
        label: String,
        previous: String?,
        edit: ProxyCredentialEdit,
    ): String? =
        when (edit) {
            ProxyCredentialEdit.Keep -> {
                previous
            }

            ProxyCredentialEdit.Remove -> {
                null
            }

            is ProxyCredentialEdit.Set -> {
                val supplied = edit.credentials
                val saved = previous?.let { decrypt(label, it) }
                if (saved?.username == supplied.username && saved.password == supplied.password) {
                    previous
                } else {
                    val json =
                        buildJsonObject {
                            put("username", supplied.username)
                            put("password", supplied.password)
                        }
                    cipher.encrypt(json.toString(), label)
                }
            }
        }

    private fun decrypt(
        label: String,
        encrypted: String,
    ): ProxyCredentials {
        val fields = Json.parseToJsonElement(cipher.decrypt(encrypted, label)).jsonObject
        return ProxyCredentials(fields.getValue("username").jsonPrimitive.content, fields.getValue("password").jsonPrimitive.content)
    }
}
