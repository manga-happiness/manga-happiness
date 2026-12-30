package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.runner.ChallengeSolver
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerUpdatePolicy
import app.mangahappiness.domain.models.runner.SolverScope
import app.mangahappiness.domain.models.runner.SolverService
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class RunnerSettingsPersistenceTest {
    @TempDir lateinit var directory: Path

    private val flareSolverr = ChallengeSolver("flare", "FlareSolverr", "http://flaresolverr:8191/v1", timeoutSeconds = 90)
    private val trawl = ChallengeSolver("trawl", "trawl", "http://trawl:8191", enabled = false, service = SolverService.TRAWL)

    @Test
    fun `the list of solvers keeps its order through moves, edits and removals`() {
        val store = PersistenceFixture(directory.resolve("solvers.sqlite")).bean<RunnerSettingsStore>()
        val third = ChallengeSolver("third", "Third", "http://third:8191")
        for (solvers in listOf(
            listOf(flareSolverr, trawl),
            listOf(trawl.copy(enabled = true), third, flareSolverr.copy(name = "First")),
            listOf(third, trawl.copy(scopes = setOf(SolverScope.SITE_CHECKS))),
            listOf(third, trawl.copy(service = SolverService.FLARESOLVERR, scopes = setOf(SolverScope.CHALLENGES))),
            emptyList(),
        )) {
            store.saveRunnerSettings(RunnerSettings(solvers = solvers))
            assertEquals(solvers, store.runnerSettings().solvers)
        }
    }

    @Test
    fun `the single FlareSolverr of an earlier version becomes the first solver`() {
        val locations = listOf(BusinessPersistence.MIGRATIONS, "classpath:db/single-solver")
        val store = PersistenceFixture(directory.resolve("upgraded.sqlite"), locations).bean<RunnerSettingsStore>()
        val settings = store.runnerSettings()
        val solver = settings.solvers.single()
        // It keeps doing what it did: challenges and pages, and no check of a site.
        assertEquals(SolverService.FLARESOLVERR to setOf(SolverScope.CHALLENGES, SolverScope.PAGES), solver.service to solver.scopes)
        assertEquals(flareSolverr.copy(id = solver.id), solver)
        assertEquals(3, settings.workers)

        store.saveRunnerSettings(settings.copy(solvers = listOf(trawl, solver)))
        assertEquals(listOf(trawl, solver), store.runnerSettings().solvers)
    }

    @Test
    fun `runner settings start with the defaults and keep every saved value`() {
        val store = PersistenceFixture(directory.resolve("business.sqlite")).bean<RunnerSettingsStore>()
        assertEquals(RunnerSettings(), store.runnerSettings())
        assertEquals(4, store.runnerSettings().onlineImagesPerReading)
        val saved =
            RunnerSettings(
                idleMinutes = 0,
                recycleMegabytes = 1024,
                workers = 3,
                solverIdleMinutes = 7,
                solvers = listOf(flareSolverr, trawl),
                imageOverflowEnabled = false,
                imageOverflowQuotaMegabytes = 64,
                stalledClientSeconds = 30,
                updatePolicy = RunnerUpdatePolicy.OFF,
                onlineImagesPerReading = 10,
            )
        store.saveRunnerSettings(saved)
        assertEquals(saved, store.runnerSettings())
        store.saveRunnerSettings(saved.copy(onlineImagesPerReading = 1))
        assertEquals(1, store.runnerSettings().onlineImagesPerReading)
    }
}
