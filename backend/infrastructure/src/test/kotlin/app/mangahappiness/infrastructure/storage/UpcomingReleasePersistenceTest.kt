package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.UpcomingRelease
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.ChapterUpdateStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

@WithPersistence
class UpcomingReleasePersistenceTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `calendar reads only eligible personal works and follows the persisted schedule`() {
        val fixture = PersistenceFixture(directory.resolve("calendar.sqlite"))
        val catalog = libraryRepository(fixture)
        val users = fixture.bean<UserStore>()
        val links = fixture.bean<PersonalLibraryStore>()
        val schedules = fixture.bean<ChapterCheckStore>()
        val updates = fixture.bean<ChapterUpdateStore>()

        fun account(name: String): String =
            UUID.randomUUID().toString().also { id ->
                users.create(User(id, Username.parse(name), UserRole.READER, false, 1, 1, 1), "hash")
            }

        val ana = account("ana")
        val bia = account("bia")

        fun work(
            name: String,
            at: Long?,
            status: String = "ongoing",
        ): String {
            val manga = Manga(SourceReference("source", name, "{}"), name, status = status)
            val id = catalog.add(CatalogSnapshot(MangaDetails(manga, emptyList()), 100)).libraryId
            schedules.saveSchedule(WorkCheckSchedule(id, nextCheckAt = at))
            return id
        }

        val shared = work("Shared", 100)
        val last = work("Last", 199)
        val exclusive = work("Exclusive", 170)
        val unbound = work("Unbound", 120)
        val excluded = setOf(work("Before", 99), work("After", 200), work("No schedule", null), work("Finished", 150, "completed"), unbound)
        links.add(ana, excluded + shared + last)
        links.add(bia, setOf(shared, exclusive))
        fixture.write {
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq unbound }) {
                it[sourceId] = null
                it[mangaId] = null
                it[sourceRevision] = null
            }
        }

        assertEquals(
            listOf(UpcomingRelease(shared, "source", "Shared", 100), UpcomingRelease(last, "source", "Last", 199)),
            updates.upcomingReleases(ana, 100, 200),
        )
        assertEquals(listOf(shared, exclusive), updates.upcomingReleases(bia, 100, 200).map { it.libraryId })
        links.remove(ana, last)
        schedules.saveSchedule(WorkCheckSchedule(shared, nextCheckAt = 180))
        assertEquals(listOf(UpcomingRelease(shared, "source", "Shared", 180)), updates.upcomingReleases(ana, 100, 200))
        assertEquals(listOf(exclusive, shared), updates.upcomingReleases(bia, 100, 200).map { it.libraryId })
    }
}
