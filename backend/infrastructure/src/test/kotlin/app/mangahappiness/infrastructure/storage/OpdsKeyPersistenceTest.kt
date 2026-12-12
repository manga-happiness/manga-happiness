package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.services.ReadingApiKeyService
import app.mangahappiness.application.stores.NsfwPreferenceStore
import app.mangahappiness.application.stores.ReadingApiKeyStore
import app.mangahappiness.application.stores.TrackerConnectionStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.apikey.CbzMediaType
import app.mangahappiness.domain.models.apikey.OpdsAutomation
import app.mangahappiness.domain.models.apikey.OpdsKeyOptions
import app.mangahappiness.domain.models.apikey.ReadingApiKeyRuleViolation
import app.mangahappiness.domain.models.apikey.ReadingApiKeyScope
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

@WithPersistence
class OpdsKeyPersistenceTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `OPDS options survive reopening the database and editing keeps the id and the secret`() {
        val path = directory.resolve("opds.sqlite")
        val fixture = PersistenceFixture(path)
        val ana = user("ana", UserRole.CURATOR).also { fixture.bean<UserStore>().create(it, "hash") }
        val service = ReadingApiKeyService(fixture.bean<ReadingApiKeyStore>())
        val issued = service.create(ana.id, "Tablet", listOf("reading", "opds"), UserRole.CURATOR)
        assertEquals(OpdsKeyOptions(), issued.key.opds)
        assertEquals(setOf(ReadingApiKeyScope.READING, ReadingApiKeyScope.OPDS), issued.key.scopes)

        val options = OpdsKeyOptions(false, true, false, CbzMediaType.LEGACY, setOf(OpdsAutomation.Readahead, OpdsAutomation.Removal))
        service.saveOpds(ana.id, UserRole.CURATOR, issued.key.id, options)
        val hash = SqliteBackupDatabase.rows(path, "reading_api_keys", listOf("key_id", "secret_hash"))

        val reopened = ReadingApiKeyService(PersistenceFixture(path).bean<ReadingApiKeyStore>())
        val stored = reopened.list(ana.id).single()
        assertEquals(issued.key.id, stored.id)
        assertEquals(options, stored.opds)
        assertEquals(hash, SqliteBackupDatabase.rows(path, "reading_api_keys", listOf("key_id", "secret_hash")))
        assertEquals(options, reopened.authenticate(issued.secret, ReadingApiKeyScope.OPDS)?.opds)
        assertEquals(
            AccountFailure.API_KEY_NOT_FOUND,
            assertThrows<AccountFailure> { reopened.saveOpds(UUID.randomUUID().toString(), UserRole.ADMIN, issued.key.id, options) }.code,
        )
    }

    @Test
    fun `each API needs its own scope`() {
        val fixture = PersistenceFixture(directory.resolve("scopes.sqlite"))
        val ana = user("ana", UserRole.READER).also { fixture.bean<UserStore>().create(it, "hash") }
        val service = ReadingApiKeyService(fixture.bean<ReadingApiKeyStore>())
        val reading = service.create(ana.id, "Reading only")
        val opds = service.create(ana.id, "OPDS only", listOf("opds"))
        assertNotNull(service.authenticate(reading.secret, ReadingApiKeyScope.READING))
        assertNull(service.authenticate(reading.secret, ReadingApiKeyScope.OPDS))
        assertNotNull(service.authenticate(opds.secret, ReadingApiKeyScope.OPDS))
        assertNull(service.authenticate(opds.secret))
    }

    @Test
    fun `automations follow the role and the tracker connections of the owner`() {
        val fixture = PersistenceFixture(directory.resolve("automations.sqlite"))
        val users = fixture.bean<UserStore>()
        val trackers = fixture.bean<TrackerConnectionStore>()
        val ana = user("ana", UserRole.CURATOR).also { users.create(it, "hash") }
        val bia = user("bia", UserRole.READER).also { users.create(it, "hash") }
        val anilist = trackers.create(ana.id, "anilist", TrackerAccount("1", "ana"), TrackerCredentials("token"))
        val mal = trackers.create(ana.id, "myanimelist", TrackerAccount("2", "ana_mal"), TrackerCredentials("token"))
        val service =
            ReadingApiKeyService(fixture.bean<ReadingApiKeyStore>(), connections = { id ->
                trackers.connections(id).map { it.id }
            })

        val chosen = setOf(OpdsAutomation.Readahead, OpdsAutomation.Tracker(anilist.id), OpdsAutomation.Tracker(mal.id))
        val key = service.create(ana.id, "Tablet", listOf("opds"), UserRole.CURATOR, OpdsKeyOptions(automations = chosen))
        assertEquals(chosen, service.authenticate(key.secret, ReadingApiKeyScope.OPDS)?.opds?.automations)

        // A reader may not add readahead, and the curator's choice survives a save made as a reader.
        val readerKey = service.create(bia.id, "Phone", listOf("opds"))
        assertEquals(
            ReadingApiKeyRuleViolation.INVALID_AUTOMATION,
            assertThrows<ReadingApiKeyRuleViolation> {
                service.saveOpds(bia.id, UserRole.READER, readerKey.key.id, OpdsKeyOptions(automations = setOf(OpdsAutomation.Readahead)))
            }.code,
        )
        val saved = service.saveOpds(ana.id, UserRole.READER, key.key.id, OpdsKeyOptions(automations = setOf(OpdsAutomation.Removal)))
        assertEquals(setOf(OpdsAutomation.Removal, OpdsAutomation.Readahead), saved.opds.automations)

        // Removing a connection drops its item from the owner's keys only.
        val other =
            service.create(
                bia.id,
                "Other",
                listOf("opds"),
                UserRole.READER,
                OpdsKeyOptions(automations = setOf(OpdsAutomation.Removal)),
            )
        assertTrue(trackers.delete(ana.id, mal.id))
        assertEquals(
            setOf(OpdsAutomation.Removal, OpdsAutomation.Readahead),
            service
                .list(ana.id)
                .single { it.id == key.key.id }
                .opds.automations,
        )
        assertEquals(
            setOf(OpdsAutomation.Removal),
            service
                .list(bia.id)
                .single { it.id == other.key.id }
                .opds.automations,
        )
        assertEquals(
            listOf(OpdsAutomation.Readahead, OpdsAutomation.Removal, OpdsAutomation.Tracker(anilist.id)),
            service.automationChoices(ana.id, UserRole.CURATOR),
        )
    }

    @Test
    fun `the OPDS NSFW preference starts on and changes apart from the list preference`() {
        val fixture = PersistenceFixture(directory.resolve("nsfw.sqlite"))
        val ana = user("ana", UserRole.READER).also { fixture.bean<UserStore>().create(it, "hash") }
        val store = fixture.bean<NsfwPreferenceStore>()
        assertTrue(store.hideNsfwOpds(ana.id))
        store.saveHideNsfw(ana.id, false)
        assertTrue(store.hideNsfwOpds(ana.id))
        store.saveHideNsfwOpds(ana.id, false)
        assertFalse(store.hideNsfwOpds(ana.id))
        assertFalse(store.hideNsfw(ana.id))
        assertThrows<AccountFailure> { store.hideNsfwOpds(UUID.randomUUID().toString()) }
    }

    private fun user(
        name: String,
        role: UserRole,
    ) = User(UUID.randomUUID().toString(), Username.parse(name), role, false, 1, 1, 1)
}
