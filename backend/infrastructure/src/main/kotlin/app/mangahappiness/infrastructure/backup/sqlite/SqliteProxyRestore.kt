package app.mangahappiness.infrastructure.backup.sqlite

import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.infrastructure.security.SecretCipher
import java.security.SecureRandom
import java.sql.Connection

internal class SqliteProxyRestore(
    private val connection: Connection,
    private val cipher: SecretCipher,
    groups: Set<BackupGroup>,
) {
    private val tables =
        buildList {
            if (BackupGroup.SETTINGS in groups) add(Table("outbound_proxies", "stable_key", hasMode = false))
            if (BackupGroup.SOURCES in groups) add(Table("source_proxy_modes", "source_id", hasMode = true))
        }
    private val previous = tables.associateWith(::rows)
    private val listRevision = if (BackupGroup.SETTINGS in groups) listRevision() else null

    fun reconcile() {
        val random = SecureRandom()
        for (table in tables) {
            val prior = previous.getValue(table)
            val sql = "UPDATE ${table.name} SET revision = ?, credential_expected = ? WHERE ${table.key} = ?"
            connection.prepareStatement(sql).use { update ->
                for ((key, current) in rows(table)) {
                    val old = prior[key]
                    val label = "${table.name}:$key"
                    val revision =
                        when {
                            old == null -> random.nextLong(1, 1L shl 61)
                            sameRoute(old, current, label) -> old.revision
                            else -> Math.incrementExact(maxOf(old.revision, current.revision))
                        }
                    update.setLong(1, revision)
                    update.setBoolean(2, current.credentialExpected || current.credential != null)
                    update.setString(3, key)
                    update.addBatch()
                }
                update.executeBatch()
            }
        }
        if (listRevision != null) {
            val revision = Math.incrementExact(maxOf(listRevision, listRevision()))
            connection.prepareStatement("UPDATE proxy_settings SET list_revision = ? WHERE id = 1").use {
                it.setLong(1, revision)
                it.executeUpdate()
            }
        }
    }

    private fun sameRoute(
        old: Row,
        current: Row,
        label: String,
    ): Boolean =
        old.mode == current.mode &&
            old.host == current.host &&
            old.port == current.port &&
            (
                old.credential == current.credential ||
                    old.credential?.let { cipher.decrypt(it, label) } == current.credential?.let { cipher.decrypt(it, label) }
            )

    private fun rows(table: Table): Map<String, Row> {
        val mode = if (table.hasMode) "mode" else "NULL"
        val sql = "SELECT ${table.key}, $mode, host, port, credential, revision, credential_expected FROM ${table.name}"
        return connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { result ->
                buildMap {
                    while (result.next()) {
                        put(
                            result.getString(1),
                            Row(
                                result.getString(2),
                                result.getString(3),
                                result.getString(4),
                                result.getString(5),
                                result.getLong(6),
                                result.getBoolean(7),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun listRevision(): Long =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT list_revision FROM proxy_settings WHERE id = 1").use { row ->
                check(row.next())
                row.getLong(1)
            }
        }

    private data class Table(
        val name: String,
        val key: String,
        val hasMode: Boolean,
    )

    private data class Row(
        val mode: String?,
        val host: String?,
        val port: String?,
        val credential: String?,
        val revision: Long,
        val credentialExpected: Boolean,
    )
}
