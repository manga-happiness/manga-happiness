package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.infrastructure.distribution.RepositoryHeaderRecords
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.RepositoryHeadersTable
import app.mangahappiness.infrastructure.storage.field
import app.mangahappiness.infrastructure.storage.scalar
import kotlinx.serialization.json.JsonArray
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** Headers of private source repositories, encrypted per repository URL in short write transactions. */
internal class RepositoryHeaderPersistenceAdapter(
    private val db: BusinessDatabase,
    private val cipher: SecretCipher,
    private val now: () -> Long = System::currentTimeMillis,
) : RepositoryHeaderRecords {
    override fun headers(url: String): List<RepositoryHeader> =
        db.read {
            RepositoryHeadersTable
                .selectAll()
                .where { RepositoryHeadersTable.url eq url }
                .singleOrNull()
                ?.let { decode(url, it[RepositoryHeadersTable.headers]) }
                .orEmpty()
        }

    override fun replace(
        url: String,
        headers: List<RepositoryHeader>,
    ) = db.write {
        val existing = RepositoryHeadersTable.selectAll().where { RepositoryHeadersTable.url eq url }.singleOrNull()
        if (headers.isEmpty()) {
            if (existing != null) {
                val id = existing[RepositoryHeadersTable.id]
                RepositoryHeadersTable.deleteWhere { RepositoryHeadersTable.id eq id }
            }
            return@write
        }
        val encoded = JsonValues.encode(headers.map { mapOf("name" to it.name, "value" to it.value) })
        val sealed = cipher.encrypt(encoded, context(url))
        val time = now()
        if (existing == null) {
            RepositoryHeadersTable.insert {
                it[RepositoryHeadersTable.url] = url
                it[RepositoryHeadersTable.headers] = sealed
                it[updatedAt] = time
            }
        } else {
            RepositoryHeadersTable.update({ RepositoryHeadersTable.id eq existing[RepositoryHeadersTable.id] }) {
                it[RepositoryHeadersTable.headers] = sealed
                it[updatedAt] = time
            }
        }
        Unit
    }

    private fun decode(
        url: String,
        sealed: String,
    ): List<RepositoryHeader> {
        val document = JsonValues.parse(cipher.decrypt(sealed, context(url)))
        check(document is JsonArray)
        return document.map { header -> RepositoryHeader(scalar(header.field("name")), scalar(header.field("value"))) }
    }

    private fun context(url: String) = "repository-headers:$url"
}
