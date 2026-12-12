package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.RealTimeConversionFailure
import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionSettings
import app.mangahappiness.application.stores.OpdsSettingsStore
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionRuleConsumersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionRuleSourcesTable
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class RealTimeConversionPersistenceTest {
    @TempDir
    lateinit var directory: Path

    private val apiOnly =
        RealTimeConversionRule(
            enabled = true,
            consumers = setOf(ImageConsumer.READING_API),
            origin = ImageOriginScope.DOWNLOADED_ONLY,
            target =
                RealTimeConversionTarget.Convert(
                    ImageConversionTarget(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP, ImageFormat.AVIF)),
                ),
        )
    private val everyoneKeeps =
        RealTimeConversionRule(
            enabled = false,
            consumers = ImageConsumer.entries.toSet(),
            origin = ImageOriginScope.ALL,
            target = RealTimeConversionTarget.DoNotConvert,
        )
    private val onlinePng =
        RealTimeConversionRule(
            enabled = true,
            consumers = setOf(ImageConsumer.WEB_READER),
            origin = ImageOriginScope.ONLINE_ONLY,
            target = RealTimeConversionTarget.Convert(ImageConversionTarget(ImageEncoding.Png, setOf(ImageFormat.GIF))),
        )

    private fun rules(settings: RealTimeConversionSettings) = settings.rules.map { it.rule }

    @Test
    fun `the first read is an empty list at revision 0 with two slots`() {
        val store = PersistenceFixture(directory.resolve("empty.sqlite")).bean<RealTimeConversionStore>()
        assertEquals(RealTimeConversionSettings(0, 2, emptyList()), store.settings())
    }

    @Test
    fun `the list round-trips with its order, consumers, origins, targets and filters`() {
        val fixture = PersistenceFixture(directory.resolve("round-trip.sqlite"))
        val store = fixture.bean<RealTimeConversionStore>()
        val saved = store.replace(0, listOf(apiOnly, everyoneKeeps, onlinePng).map { RealTimeConversionRuleEdit(null, it) }, 3)
        assertEquals(1, saved.revision)
        assertEquals(3, saved.slots)
        assertEquals(listOf(apiOnly, everyoneKeeps, onlinePng), rules(saved))
        assertEquals(saved, store.settings())
        assertEquals(
            3,
            saved.rules
                .map { it.id }
                .toSet()
                .size,
        )
        assertEquals(listOf(1L, 1L, 1L), saved.rules.map { it.revision })

        // Reordering keeps ids and revisions; a changed rule gets a new revision; a removed rule takes its children.
        val (api, keeps, png) = saved.rules
        val enabled = everyoneKeeps.copy(enabled = true)
        val reordered =
            store.replace(
                saved.revision,
                listOf(RealTimeConversionRuleEdit(png.id, onlinePng), RealTimeConversionRuleEdit(keeps.id, enabled)),
                3,
            )
        assertEquals(listOf(png.id, keeps.id), reordered.rules.map { it.id })
        assertEquals(listOf(onlinePng, enabled), rules(reordered))
        assertEquals(listOf(1L, 2L), reordered.rules.map { it.revision })
        assertNotEquals(api.id, reordered.rules.first().id)
        fixture.persistence.db.read {
            assertEquals(
                ImageConsumer.entries.size + 1L,
                RealTimeConversionRuleConsumersTable.selectAll().count(),
                "one consumer row per consumer of the kept rules",
            )
            assertEquals(1, RealTimeConversionRuleSourcesTable.selectAll().count(), "only the converting rule keeps its filter")
        }
    }

    @Test
    fun `a stale revision or an unknown rule is refused and changes nothing`() {
        val store = PersistenceFixture(directory.resolve("stale.sqlite")).bean<RealTimeConversionStore>()
        val saved = store.replace(0, listOf(RealTimeConversionRuleEdit(null, apiOnly)), 4)

        val stale = assertThrows<RealTimeConversionFailure> { store.replace(0, emptyList(), 1) }
        assertEquals(RealTimeConversionFailure.STALE_REVISION, stale.code)
        assertEquals(saved, store.settings())

        val unknown =
            assertThrows<RealTimeConversionFailure> {
                store.replace(saved.revision, listOf(RealTimeConversionRuleEdit("missing", onlinePng)), 1)
            }
        assertEquals(RealTimeConversionFailure.UNKNOWN_RULE, unknown.code)
        val id = saved.rules.single().id
        val repeated =
            assertThrows<RealTimeConversionFailure> {
                store.replace(saved.revision, listOf(RealTimeConversionRuleEdit(id, apiOnly), RealTimeConversionRuleEdit(id, onlinePng)), 1)
            }
        assertEquals(RealTimeConversionFailure.UNKNOWN_RULE, repeated.code)
        assertEquals(saved, store.settings(), "the revision, the list and the limit stay")
    }

    @Test
    fun `the slot limit survives reopening the database`() {
        val path = directory.resolve("slots.sqlite")
        val saved = PersistenceFixture(path).bean<RealTimeConversionStore>().replace(0, emptyList(), 5)

        val reopened = PersistenceFixture(path).bean<RealTimeConversionStore>()
        assertEquals(RealTimeConversionSettings(saved.revision, 5, emptyList()), reopened.settings())
    }

    @Test
    fun `the OPDS archive choice starts checked, survives reopening and stays when a save omits it`() {
        val path = directory.resolve("archives.sqlite")
        val store = PersistenceFixture(path).bean<RealTimeConversionStore>()
        assertEquals(true, store.settings().convertOpdsArchives)
        val off = store.replace(0, emptyList(), 2, false)
        val kept = PersistenceFixture(path).bean<RealTimeConversionStore>().replace(off.revision, emptyList(), 3)
        assertEquals(false, kept.convertOpdsArchives)
        assertEquals(false, PersistenceFixture(path).bean<RealTimeConversionStore>().settings().convertOpdsArchives)
    }

    @Test
    fun `OPDS starts allowed and the choice survives reopening`() {
        val path = directory.resolve("opds.sqlite")
        val store = PersistenceFixture(path).bean<OpdsSettingsStore>()
        assertEquals(true, store.opdsAllowed())
        store.saveOpdsAllowed(false)
        assertEquals(false, PersistenceFixture(path).bean<OpdsSettingsStore>().opdsAllowed())
    }
}
