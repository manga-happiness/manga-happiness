package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.domain.models.apikey.CbzMediaType
import app.mangahappiness.domain.models.apikey.OpdsAutomation
import app.mangahappiness.domain.models.apikey.OpdsKeyOptions
import app.mangahappiness.infrastructure.storage.exposed.tables.ReadingApiKeysTable
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * The OPDS options of a reading API key in its `opds_*` columns. Automations are a sorted JSON list of
 * their wire names; an item this version does not know (a tampered backup) is dropped on read.
 * Tracker items name connections by their public id, so removing a connection drops its item from
 * every key of the owner in the removal's transaction ([removeTracker]).
 */
internal object ReadingApiKeyOpdsColumns {
    fun read(row: ResultRow): OpdsKeyOptions =
        OpdsKeyOptions(
            recordProgress = row[ReadingApiKeysTable.opdsRecordProgress],
            markReadOnDownload = row[ReadingApiKeysTable.opdsMarkReadOnDownload],
            titleState = row[ReadingApiKeysTable.opdsTitleState],
            cbzMediaType = CbzMediaType.valueOf(row[ReadingApiKeysTable.opdsCbzMediaType]),
            automations = decode(row[ReadingApiKeysTable.opdsAutomations]),
        )

    fun write(
        statement: UpdateBuilder<*>,
        options: OpdsKeyOptions,
    ) {
        statement[ReadingApiKeysTable.opdsRecordProgress] = options.recordProgress
        statement[ReadingApiKeysTable.opdsMarkReadOnDownload] = options.markReadOnDownload
        statement[ReadingApiKeysTable.opdsTitleState] = options.titleState
        statement[ReadingApiKeysTable.opdsCbzMediaType] = options.cbzMediaType.name
        statement[ReadingApiKeysTable.opdsAutomations] = encode(options.automations)
    }

    /** Drops the item of tracker connection [connectionId] from every key of the user with internal id [userId]. */
    fun removeTracker(
        userId: Int,
        connectionId: String,
    ) {
        val item = OpdsAutomation.Tracker(connectionId)
        ReadingApiKeysTable
            .selectAll()
            .where { ReadingApiKeysTable.userId eq userId }
            .map { it[ReadingApiKeysTable.id] to decode(it[ReadingApiKeysTable.opdsAutomations]) }
            .filter { (_, automations) -> item in automations }
            .forEach { (id, automations) ->
                ReadingApiKeysTable.update({ ReadingApiKeysTable.id eq id }) { it[opdsAutomations] = encode(automations - item) }
            }
    }

    private fun decode(value: String): Set<OpdsAutomation> =
        Json
            .decodeFromString<List<String>>(value)
            .mapNotNullTo(linkedSetOf()) { runCatching { OpdsAutomation.fromWire(it) }.getOrNull() }

    private fun encode(automations: Set<OpdsAutomation>): String = Json.encodeToString(automations.map { it.wire }.sorted())
}
