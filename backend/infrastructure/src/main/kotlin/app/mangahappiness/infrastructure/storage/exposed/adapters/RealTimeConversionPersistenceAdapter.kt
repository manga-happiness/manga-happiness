package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.RealTimeConversionFailure
import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionRuleEntry
import app.mangahappiness.application.models.RealTimeConversionSettings
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionRuleConsumersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionRuleSourcesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionRulesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionSettingsTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

/**
 * The real-time conversion rules and their limit. A save checks the list revision with a conditional
 * update of the singleton row and rewrites the positions in the same short write transaction; a
 * refused save throws, so the transaction rolls back and nothing changes.
 */
internal class RealTimeConversionPersistenceAdapter(
    private val db: BusinessDatabase,
) : RealTimeConversionStore {
    private val table = RealTimeConversionRulesTable
    private val consumers = RealTimeConversionRuleConsumersTable
    private val sources = RealTimeConversionRuleSourcesTable
    private val settings = RealTimeConversionSettingsTable

    override fun settings(): RealTimeConversionSettings = db.read { load() }

    override fun replace(
        expectedRevision: Long,
        rules: List<RealTimeConversionRuleEdit>,
        slots: Int,
        convertOpdsArchives: Boolean?,
    ): RealTimeConversionSettings =
        db.write {
            val updated =
                settings.update({ (settings.id eq 1) and (settings.listRevision eq expectedRevision) }) {
                    it[listRevision] = Math.incrementExact(expectedRevision)
                    it[conversionSlots] = slots
                    if (convertOpdsArchives != null) it[settings.convertOpdsArchives] = convertOpdsArchives
                }
            if (updated == 0) throw RealTimeConversionFailure(RealTimeConversionFailure.STALE_REVISION)
            val existing = load().rules.associateBy { it.id }
            val rowIds = table.selectAll().associate { it[table.stableKey] to it[table.id] }
            val retained = rules.mapNotNull { it.id }
            if (retained.size != retained.toSet().size || !retained.all(existing::containsKey)) {
                throw RealTimeConversionFailure(RealTimeConversionFailure.UNKNOWN_RULE)
            }
            // Retained rules move out of the way of the new positions; removed rules take their children with them.
            existing.keys.forEachIndexed { index, id ->
                if (id in retained) {
                    table.update({ table.stableKey eq id }) { it[position] = -index - 1 }
                } else {
                    table.deleteWhere { stableKey eq id }
                }
            }
            rules.forEachIndexed { position, edit ->
                val previous = edit.id?.let { existing.getValue(it) to rowIds.getValue(it) }
                save(position, edit.rule, previous)
            }
            load()
        }

    private fun save(
        position: Int,
        rule: RealTimeConversionRule,
        previous: Pair<RealTimeConversionRuleEntry, Int>?,
    ) {
        val id =
            if (previous == null) {
                table.insert {
                    it[stableKey] = UUID.randomUUID().toString()
                    write(it, position, rule, FIRST_REVISION)
                }[table.id]
            } else {
                val (entry, rowId) = previous
                val revision = if (entry.rule == rule) entry.revision else Math.incrementExact(entry.revision)
                table.update({ table.id eq rowId }) { write(it, position, rule, revision) }
                consumers.deleteWhere { ruleId eq rowId }
                sources.deleteWhere { ruleId eq rowId }
                rowId
            }
        consumers.batchInsert(rule.consumers.sortedBy { it.name }, shouldReturnGeneratedValues = false) {
            this[consumers.ruleId] = id
            this[consumers.consumer] = it.name
        }
        val target = rule.target as? RealTimeConversionTarget.Convert ?: return
        sources.batchInsert(target.target.sources.sortedBy { it.name }, shouldReturnGeneratedValues = false) {
            this[sources.ruleId] = id
            this[sources.format] = it.name
        }
    }

    private fun write(
        row: UpdateBuilder<*>,
        position: Int,
        rule: RealTimeConversionRule,
        revision: Long,
    ) {
        val encoding = (rule.target as? RealTimeConversionTarget.Convert)?.target?.encoding
        row[table.position] = position
        row[table.enabled] = rule.enabled
        row[table.origin] = rule.origin.name
        row[table.targetFormat] = encoding?.format?.name
        row[table.quality] = encoding?.let(::qualityOf)
        row[table.revision] = revision
    }

    /** Reads the settings inside the caller's transaction. */
    private fun load(): RealTimeConversionSettings {
        val row = settings.selectAll().single()
        val consumersOf =
            consumers.selectAll().groupBy({ it[consumers.ruleId] }, { ImageConsumer.valueOf(it[consumers.consumer]) })
        val sourcesOf = sources.selectAll().groupBy({ it[sources.ruleId] }, { ImageFormat.valueOf(it[sources.format]) })
        val entries =
            table.selectAll().orderBy(table.position to SortOrder.ASC).map { rule ->
                val id = rule[table.id]
                val target =
                    RealTimeConversionTarget.of(
                        rule[table.targetFormat]?.let(ImageFormat::valueOf),
                        rule[table.quality],
                        sourcesOf[id]?.toSet(),
                    )
                RealTimeConversionRuleEntry(
                    rule[table.stableKey],
                    rule[table.revision],
                    RealTimeConversionRule(
                        rule[table.enabled],
                        consumersOf[id].orEmpty().toSet(),
                        ImageOriginScope.valueOf(rule[table.origin]),
                        target,
                    ),
                )
            }
        return RealTimeConversionSettings(
            row[settings.listRevision],
            row[settings.conversionSlots],
            entries,
            row[settings.convertOpdsArchives],
        )
    }

    private fun qualityOf(encoding: ImageEncoding): Int? =
        when (encoding) {
            is ImageEncoding.Jpeg -> encoding.quality
            is ImageEncoding.Webp -> encoding.quality
            else -> null
        }

    private companion object {
        const val FIRST_REVISION = 1L
    }
}
