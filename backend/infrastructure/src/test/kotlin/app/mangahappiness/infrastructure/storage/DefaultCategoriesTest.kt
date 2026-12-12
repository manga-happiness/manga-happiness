package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.services.CategoryService
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerDefaultCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserDefaultCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

/** Default categories: kept per server and per account, applied only when a work or a link is created. */
@WithPersistence
class DefaultCategoriesTest {
    @TempDir lateinit var directory: Path

    private fun work(id: String) =
        CatalogSnapshot(
            MangaDetails(
                Manga(SourceReference("toon", id, """{"id":"$id"}"""), "Obra $id"),
                listOf(Chapter(SourceReference("toon", "$id-1", """{"id":"$id-1"}"""), id, "Capítulo 1", "1")),
                "fixture-a",
            ),
            1,
        )

    private inner class Context {
        val database =
            PersistenceFixture(
                directory.resolve("defaults-${UUID.randomUUID()}.sqlite"),
            ).also { it.installFixtureSource("toon") }
        val store = database.bean<CategoryStore>()
        val personal = database.bean<PersonalLibraryStore>()
        val users = database.bean<UserStore>()
        val library = libraryRepository(database)
        val service = CategoryService(store, library)

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)
            users.create(user, "hash")
            return user.id
        }

        fun userId(publicId: String): Int =
            database.persistence.db.read {
                UsersTable
                    .select(UsersTable.id)
                    .where { UsersTable.publicId eq publicId }
                    .single()[UsersTable.id]
            }

        fun serverDefaultRows(): Int = database.persistence.db.read { ServerDefaultCategoriesTable.selectAll().count().toInt() }

        fun personalDefaultRows(): Int = database.persistence.db.read { UserDefaultCategoriesTable.selectAll().count().toInt() }
    }

    @Test
    fun `the schema cascades defaults with their category or account and keeps them inside the account`() {
        val context = Context()
        val weekly = context.service.create("Semanal")
        context.service.saveDefaults(setOf(weekly.id))
        val ana = context.user("ana")
        val bia = context.user("bia")
        val reading = context.personal.createCategory(ana, "Lendo")
        val later = context.personal.createCategory(bia, "Depois")
        context.personal.setDefaultCategories(ana, setOf(reading.id))
        context.personal.setDefaultCategories(bia, setOf(later.id))

        // A personal default that names another account's category breaks the composite key.
        val anaId = context.userId(ana)
        assertThrows<Exception> {
            context.database.write {
                UserDefaultCategoriesTable.insert {
                    it[userId] = anaId
                    it[categoryId] = later.id
                }
            }
        }
        assertEquals(2, context.personalDefaultRows())

        // Removing the rows the defaults point at, outside the adapters, cascades.
        context.database.write {
            ServerCategoriesTable.deleteWhere {
                ServerCategoriesTable.categoryId eq weekly.id
            }
            UserCategoriesTable.deleteWhere {
                UserCategoriesTable.categoryId eq reading.id
            }
        }
        assertEquals(0, context.serverDefaultRows())
        assertEquals(setOf(later.id), context.personal.defaultCategories(bia))
        assertEquals(emptySet<String>(), context.personal.defaultCategories(ana))
        context.users.remove(bia) { _, _ -> }
        assertEquals(0, context.personalDefaultRows())
    }

    @Test
    fun `server defaults are saved whole, refuse unknown categories and leave with their category`() {
        val context = Context()
        assertEquals(emptySet<String>(), context.service.defaults())
        val weekly = context.service.create("Semanal")
        val reading = context.service.create("Lendo")
        assertEquals(setOf(weekly.id, reading.id), context.service.saveDefaults(setOf(weekly.id, reading.id)))
        assertEquals(
            AutomationFailure.CATEGORY_NOT_FOUND,
            assertThrows<AutomationFailure> { context.service.saveDefaults(setOf(weekly.id, "missing")) }.code,
        )
        assertEquals(setOf(weekly.id, reading.id), context.service.defaults())
        context.service.remove(weekly.id)
        assertEquals(setOf(reading.id), context.service.defaults())
        assertEquals(emptySet<String>(), context.service.saveDefaults(emptySet()))
    }

    @Test
    fun `new server works take the current defaults only when they arrive`() {
        val context = Context()
        // Empty defaults create no category link.
        val bare = context.library.add(work("bare"))
        assertEquals(emptySet<String>(), context.service.categoriesOf(bare.libraryId))

        val weekly = context.service.create("Semanal")
        val reading = context.service.create("Lendo")
        context.service.saveDefaults(setOf(weekly.id))
        val a = context.library.add(work("a"))
        assertEquals(setOf(weekly.id), context.service.categoriesOf(a.libraryId))

        // A work already bound keeps its categories; changing the defaults touches no existing work.
        context.service.assign(a.libraryId, emptySet())
        context.service.saveDefaults(setOf(weekly.id, reading.id))
        assertEquals(a.libraryId, context.library.add(work("a")).libraryId)
        assertEquals(emptySet<String>(), context.service.categoriesOf(a.libraryId))
        assertEquals(emptySet<String>(), context.service.categoriesOf(bare.libraryId))

        // A migration keeps the work's categories.
        context.service.assign(bare.libraryId, setOf(reading.id))
        val migrated = context.library.migrate(bare.libraryId, bare.bindingRevision, work("moved"), "fixture-a")
        assertEquals(setOf(reading.id), context.service.categoriesOf(migrated.libraryId))

        // A work removed and added again takes the defaults of that moment.
        context.library.removeById(a.libraryId)
        context.service.saveDefaults(setOf(reading.id))
        val again = context.library.add(work("a"))
        assertEquals(setOf(reading.id), context.service.categoriesOf(again.libraryId))
    }

    @Test
    fun `personal defaults belong to their account and leave with their category`() {
        val context = Context()
        val ana = context.user("ana")
        val bia = context.user("bia")
        assertEquals(emptySet<String>(), context.personal.defaultCategories(ana))
        val reading = context.personal.createCategory(ana, "Lendo")
        val paused = context.personal.createCategory(ana, "Pausado")
        val foreign = context.personal.createCategory(bia, "Depois")
        assertEquals(setOf(reading.id, paused.id), context.personal.setDefaultCategories(ana, setOf(reading.id, paused.id)))
        assertEquals(
            AutomationFailure.CATEGORY_NOT_FOUND,
            assertThrows<AutomationFailure> { context.personal.setDefaultCategories(ana, setOf(reading.id, foreign.id)) }.code,
        )
        assertEquals(setOf(reading.id, paused.id), context.personal.defaultCategories(ana))
        assertEquals(emptySet<String>(), context.personal.defaultCategories(bia))
        context.personal.removeCategory(ana, paused.id)
        assertEquals(setOf(reading.id), context.personal.defaultCategories(ana))
    }

    @Test
    fun `only new personal links take their account's defaults`() {
        val context = Context()
        val ana = context.user("ana")
        val bia = context.user("bia")
        val carla = context.user("carla")
        val reading = context.personal.createCategory(ana, "Lendo")
        val later = context.personal.createCategory(bia, "Depois")
        context.personal.setDefaultCategories(ana, setOf(reading.id))
        context.personal.setDefaultCategories(bia, setOf(later.id))
        val a = context.library.add(work("a"))
        val b = context.library.add(work("b"))
        val c = context.library.add(work("c"))

        // One add and a batch add.
        context.personal.add(ana, setOf(a.libraryId))
        context.personal.add(ana, setOf(b.libraryId, c.libraryId))
        assertEquals(
            mapOf(a.libraryId to setOf(reading.id), b.libraryId to setOf(reading.id), c.libraryId to setOf(reading.id)),
            context.personal.memberships(ana),
        )

        // Adding a work already in the collection keeps its categories.
        context.personal.assign(ana, a.libraryId, emptySet())
        context.personal.add(ana, setOf(a.libraryId, b.libraryId))
        assertEquals(null, context.personal.memberships(ana)[a.libraryId])
        assertEquals(setOf(reading.id), context.personal.memberships(ana)[b.libraryId])

        // An account without defaults gets plain links.
        context.personal.add(carla, setOf(a.libraryId))
        assertEquals(true, context.personal.contains(carla, a.libraryId))
        assertEquals(emptyMap<String, Set<String>>(), context.personal.memberships(carla))

        // Automatic inclusion gives each opted-in account its own defaults.
        context.personal.setAutoAdd(ana, true)
        context.personal.setAutoAdd(bia, true)
        context.personal.setAutoAdd(carla, true)
        val arrived = context.library.add(work("d"))
        assertEquals(setOf(reading.id), context.personal.memberships(ana)[arrived.libraryId])
        assertEquals(setOf(later.id), context.personal.memberships(bia)[arrived.libraryId])
        assertEquals(true, context.personal.contains(carla, arrived.libraryId))
        assertEquals(null, context.personal.memberships(carla)[arrived.libraryId])
    }
}
