package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.services.ReaderPreferenceService
import app.mangahappiness.application.stores.ReaderPreferenceStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.reader.ReaderDirection
import app.mangahappiness.domain.models.reader.ReaderFit
import app.mangahappiness.domain.models.reader.ReaderMode
import app.mangahappiness.domain.models.reader.ReaderOptions
import app.mangahappiness.domain.models.reader.ReaderWorkKey
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.tables.ReaderWorkPreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

@WithPersistence
class ReaderPreferenceServiceTest {
    @TempDir lateinit var directory: Path

    private val western = ReaderOptions(direction = ReaderDirection.LTR)
    private val vertical = ReaderOptions(mode = ReaderMode.VERTICAL, fit = ReaderFit.WIDTH)

    private class Context(
        val fixture: PersistenceFixture,
    ) {
        val users = fixture.bean<UserStore>()
        val store = fixture.bean<ReaderPreferenceStore>()
        val library = libraryRepository(fixture)
        val service = ReaderPreferenceService(store, library)
        val ana = user("ana")
        val bia = user("bia")

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)
            users.create(user, "hash")
            return user.id
        }
    }

    private fun context(name: String = "reader.sqlite") = Context(PersistenceFixture(directory.resolve(name)))

    private fun snapshot(
        source: String = "toon",
        id: String = "42",
    ): CatalogSnapshot {
        val manga = Manga(SourceReference(source, id, """{"id":"$id"}"""), "Work $id")
        val chapter = Chapter(SourceReference(source, "c-$id", """{"id":"c-$id"}"""), id, "Chapter")
        return CatalogSnapshot(MangaDetails(manga, listOf(chapter)), 100)
    }

    @Test
    fun `a user without saved preferences reads with the built-in default`() {
        val context = context()
        assertEquals(ReaderOptions.DEFAULT, context.service.defaults(context.ana))
        val effective = context.service.effective(context.ana, "toon", "42")
        assertEquals(ReaderOptions.DEFAULT, effective.options)
        assertFalse(effective.customized)
    }

    @Test
    fun `defaults survive reopening and apply to every work without customization`() {
        val path = directory.resolve("defaults.sqlite")
        val context = Context(PersistenceFixture(path))
        val doubleFromTwo = ReaderOptions(doublePage = true, doublePageStart = 2)
        context.service.customize(context.ana, "toon", "1", western)
        context.service.saveDefaults(context.ana, doubleFromTwo)
        val reopened = ReaderPreferenceService(PersistenceFixture(path).bean(), libraryRepository(PersistenceFixture(path)))
        assertEquals(doubleFromTwo, reopened.defaults(context.ana))
        assertEquals(doubleFromTwo, reopened.effective(context.ana, "toon", "2").options)
        assertEquals(western, reopened.effective(context.ana, "toon", "1").options)
        assertTrue(reopened.effective(context.ana, "toon", "1").customized)
    }

    @Test
    fun `customizations belong to one user and one work, and use default deletes them`() {
        val context = context()
        context.service.customize(context.ana, "toon", "42", western)
        assertEquals(western, context.service.effective(context.ana, "toon", "42").options)
        assertEquals(ReaderOptions.DEFAULT, context.service.effective(context.ana, "toon", "43").options)
        assertEquals(ReaderOptions.DEFAULT, context.service.effective(context.bia, "toon", "42").options)
        context.service.saveDefaults(context.ana, vertical)
        assertEquals(western, context.service.effective(context.ana, "toon", "42").options)
        val reset = context.service.useDefault(context.ana, "toon", "42")
        assertEquals(vertical, reset.options)
        assertFalse(reset.customized)
        assertFalse(context.service.effective(context.ana, "toon", "42").customized)
        assertFalse(context.service.useDefault(context.ana, "toon", "42").customized)
    }

    @Test
    fun `apply to all works deletes only the caller's customizations`() {
        val context = context()
        listOf("1", "2", "3").forEach { context.service.customize(context.ana, "toon", it, western) }
        context.service.customize(context.bia, "toon", "1", vertical)
        assertEquals(3, context.service.useDefaultEverywhere(context.ana))
        listOf("1", "2", "3").forEach { assertFalse(context.service.effective(context.ana, "toon", it).customized) }
        assertEquals(vertical, context.service.effective(context.bia, "toon", "1").options)
        assertEquals(0, context.service.useDefaultEverywhere(context.ana))
    }

    @Test
    fun `adding a work moves source customizations to the entry and an entry customization wins`() {
        val context = context()
        context.service.customize(context.ana, "toon", "42", western)
        context.service.customize(context.bia, "toon", "42", vertical)
        val entry = context.library.add(snapshot())
        assertEquals(ReaderWorkKey.Library(entry.libraryId), context.service.key("toon", "42"))
        assertEquals(western, context.store.customization(context.ana, ReaderWorkKey.Library(entry.libraryId)))
        assertNull(context.store.customization(context.ana, ReaderWorkKey.Source("toon", "42")))
        assertEquals(vertical, context.service.effective(context.bia, "toon", "42").options)

        // A source row left beside an entry row (written directly) is dropped when the add runs again.
        val stray = ReaderOptions(fit = ReaderFit.WIDTH)
        context.store.saveCustomization(context.ana, ReaderWorkKey.Source("toon", "42"), stray)
        context.library.add(snapshot())
        assertNull(context.store.customization(context.ana, ReaderWorkKey.Source("toon", "42")))
        assertEquals(western, context.service.effective(context.ana, "toon", "42").options)
    }

    @Test
    fun `removing a work keeps customizations under its active binding`() {
        val context = context()
        val entry = context.library.add(snapshot())
        context.service.customize(context.ana, "toon", "42", western)
        context.store.saveCustomization(context.ana, ReaderWorkKey.Source("toon", "42"), vertical)
        context.library.remove(entry.identity)
        assertEquals(ReaderWorkKey.Source("toon", "42"), context.service.key("toon", "42"))
        assertEquals(western, context.service.effective(context.ana, "toon", "42").options)
        assertTrue(context.service.effective(context.ana, "toon", "42").customized)
    }

    @Test
    fun `migration and detachment keep the entry customization`() {
        val context = context()
        val entry = context.library.add(snapshot())
        context.service.customize(context.ana, "toon", "42", western)
        context.fixture.bind(entry.libraryId, "flix", "7")
        assertEquals(western, context.service.effective(context.ana, "flix", "7").options)
        context.fixture.bind(entry.libraryId, null, null)
        // A detached work is still found through the identity it was added with.
        assertEquals(western, context.service.effective(context.ana, "toon", "42").options)
        context.library.removeById(entry.libraryId)
        assertEquals(0, context.fixture.workPreferences())
        assertFalse(context.service.effective(context.ana, "toon", "42").customized)
    }

    @Test
    fun `preferences are removed with their user and unknown users are rejected`() {
        val context = context()
        context.service.saveDefaults(context.bia, vertical)
        context.service.customize(context.bia, "toon", "42", western)
        context.users.remove(context.bia) { _, _ -> }
        assertEquals(0, context.fixture.workPreferences())
        assertEquals(
            AccountFailure.USER_NOT_FOUND,
            assertThrows<AccountFailure> { context.service.defaults(context.bia) }.code,
        )
    }

    @Test
    fun `the schema rejects rows with both or neither key form`() {
        val context = context()
        val entry = context.library.add(snapshot())
        context.service.customize(context.ana, "toon", "42", western)
        assertThrows<ExposedSQLException> {
            context.fixture.persistence.db.write {
                val row = ReaderWorkPreferencesTable.selectAll().single()[ReaderWorkPreferencesTable.id]
                ReaderWorkPreferencesTable.update({ ReaderWorkPreferencesTable.id eq row }) {
                    it[sourceId] = "toon"
                    it[mangaId] = "42"
                }
            }
        }
        assertThrows<ExposedSQLException> {
            context.fixture.persistence.db.write {
                val row = ReaderWorkPreferencesTable.selectAll().single()[ReaderWorkPreferencesTable.id]
                ReaderWorkPreferencesTable.update({ ReaderWorkPreferencesTable.id eq row }) { it[libraryId] = null }
            }
        }
        assertEquals(western, context.store.customization(context.ana, ReaderWorkKey.Library(entry.libraryId)))
    }

    private fun PersistenceFixture.workPreferences(): Long = persistence.db.read { ReaderWorkPreferencesTable.selectAll().count() }

    private fun PersistenceFixture.bind(
        libraryId: String,
        sourceId: String?,
        mangaId: String?,
    ) = persistence.db.write {
        val changed =
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq libraryId }) {
                it[ServerLibraryEntriesTable.sourceId] = sourceId
                it[ServerLibraryEntriesTable.mangaId] = mangaId
            }
        check(changed == 1)
    }
}
