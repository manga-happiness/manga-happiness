package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.security.SecretDecryptionException
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.SecretKeyCheckTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll

/**
 * Proves at startup that the configured key is the one that encrypted this database: the first
 * start seals a known value, every later start must open it. A different key stops startup.
 */
internal class SecretKeyCheckPersistenceAdapter(
    private val db: BusinessDatabase,
    private val cipher: SecretCipher,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun verify() {
        val existing = db.read { sealed() } ?: db.write { sealed() ?: seal() }
        val opened =
            try {
                cipher.decrypt(existing, CONTEXT)
            } catch (_: SecretDecryptionException) {
                null
            }
        check(opened == CHECK) {
            "${SecretCipher.VARIABLE} is not the key that encrypted this database; start with the original key"
        }
    }

    private fun sealed(): String? =
        SecretKeyCheckTable
            .selectAll()
            .where { SecretKeyCheckTable.id eq 1 }
            .singleOrNull()
            ?.get(SecretKeyCheckTable.checkValue)

    private fun seal(): String {
        val value = cipher.encrypt(CHECK, CONTEXT)
        SecretKeyCheckTable.insert {
            it[id] = 1
            it[checkValue] = value
            it[createdAt] = now()
        }
        return value
    }

    private companion object {
        const val CHECK = "manga-happiness-secrets"
        const val CONTEXT = "secret-key-check"
    }
}
