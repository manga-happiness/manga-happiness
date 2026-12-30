package app.mangahappiness.domain

import app.mangahappiness.domain.models.runner.ChallengeSolver
import app.mangahappiness.domain.models.runner.RunnerRuleViolation
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerVersion
import app.mangahappiness.domain.models.runner.RunnerVersionRange
import app.mangahappiness.domain.models.runner.SolverScope
import app.mangahappiness.domain.models.runner.SolverService
import app.mangahappiness.domain.services.ChallengeSolverBusinessService
import app.mangahappiness.domain.services.RunnerReleaseBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RunnerRulesTest {
    private fun version(text: String) = checkNotNull(RunnerVersion.parse(text))

    @Test
    fun `versions order numerically with pre-releases before their release`() {
        val ordered = listOf("0.1.0-rc.1", "0.1.0-rc.2", "0.1.0", "0.2.0", "0.10.0", "1.0.0").map(::version)
        assertEquals(ordered, ordered.shuffled().sorted())
        assertEquals(version("143"), version("143.0.0.0"))
        assertNull(RunnerVersion.parse("01.0.0"))
        assertNull(RunnerVersion.semantic("143.0.7499.4"))
    }

    @Test
    fun `ranges admit only versions satisfying every comparator`() {
        val range = checkNotNull(RunnerVersionRange.parse(">=1.0.0 <2.0.0"))
        assertTrue(range.contains(version("1.9.9")))
        assertFalse(range.contains(version("2.0.0")))
        assertFalse(range.contains(version("1.0.0-rc.1")))
        assertTrue(checkNotNull(RunnerVersionRange.parse(">=143")).contains(version("143.0.7499.4")))
        assertFalse(checkNotNull(RunnerVersionRange.parse(">=150")).contains(version("143.0.7499.4")))
        assertNull(RunnerVersionRange.parse(">=x"))
        assertEquals(">=1.0.0 <2.0.0", RunnerReleaseBusinessService.SUPPORTED_RANGE.text)
    }

    @Test
    fun `runner settings refuse values out of range with stable codes`() {
        assertEquals(RunnerSettings.DEFAULT_WORKERS, RunnerSettings().workers)
        assertEquals(
            RunnerRuleViolation.INVALID_WORKERS,
            assertThrows(RunnerRuleViolation::class.java) { RunnerSettings(workers = 0) }.code,
        )
        assertEquals(
            RunnerRuleViolation.INVALID_IDLE,
            assertThrows(RunnerRuleViolation::class.java) { RunnerSettings(idleMinutes = -1) }.code,
        )
        RunnerSettings(idleMinutes = 0)
        assertEquals(4, RunnerSettings().onlineImagesPerReading)
        for (count in listOf(0, 11, -1)) {
            assertEquals(
                RunnerRuleViolation.INVALID_ONLINE_IMAGES,
                assertThrows(RunnerRuleViolation::class.java) { RunnerSettings(onlineImagesPerReading = count) }.code,
                count.toString(),
            )
        }
        assertEquals(listOf(1, 10), listOf(1, 10).map { RunnerSettings(onlineImagesPerReading = it).onlineImagesPerReading })
    }

    @Test
    fun `a list of solvers refuses an invalid or repeated entry by its position`() {
        val first = ChallengeSolver("a", "FlareSolverr", "http://flaresolverr:8191/v1")
        val second = ChallengeSolver("b", "trawl", "https://trawl.example", timeoutSeconds = 600)
        assertEquals(listOf(first, second), RunnerSettings(solvers = listOf(first, second)).solvers)

        fun refused(entry: ChallengeSolver) =
            assertThrows(RunnerRuleViolation::class.java) { RunnerSettings(solvers = listOf(first, entry)) }.let { it.code to it.item }
        for (url in listOf("ftp://solver", "http://user:pass@solver:8191", "http://solver:8191/\n", "solver:8191", "", "http://s#x")) {
            assertEquals(RunnerRuleViolation.INVALID_SOLVER_URL to 1, refused(second.copy(url = url)), url)
        }
        for (name in listOf("", " ", "a".repeat(81), "a\nb")) {
            assertEquals(RunnerRuleViolation.INVALID_SOLVER_NAME to 1, refused(second.copy(name = name)), name)
        }
        for (seconds in listOf(9, 601)) {
            assertEquals(RunnerRuleViolation.INVALID_SOLVER_TIMEOUT to 1, refused(second.copy(timeoutSeconds = seconds)))
        }
        val repeated =
            listOf(
                second.copy(id = "a"),
                second.copy(name = "FLARESOLVERR"),
                // The protocol always uses the same path: another one is still the same solver.
                second.copy(url = "http://FlareSolverr:8191"),
            )
        for (entry in repeated) assertEquals(RunnerRuleViolation.DUPLICATE_SOLVER to 1, refused(entry), entry.toString())
        val many = List(9) { ChallengeSolver("s$it", "Solver $it", "http://solver$it:8191") }
        assertEquals(
            RunnerRuleViolation.TOO_MANY_SOLVERS,
            assertThrows(RunnerRuleViolation::class.java) { RunnerSettings(solvers = many) }.code,
        )
    }

    @Test
    fun `an attempt uses the limit of its solver and an equal share of the time someone waits`() {
        val solvers =
            listOf(
                ChallengeSolver("a", "A", "http://a"),
                ChallengeSolver("b", "B", "http://b", enabled = false),
                ChallengeSolver("c", "C", "http://c", timeoutSeconds = 20),
            )
        val challenges = SolverScope.CHALLENGES
        val all = ChallengeSolverBusinessService.remaining(solvers, emptySet(), challenges)
        assertEquals(listOf("a", "c"), all.map { it.id })
        assertEquals(60_000, ChallengeSolverBusinessService.attemptMillis(all, null))
        assertEquals(45_000, ChallengeSolverBusinessService.attemptMillis(all, 90_000))
        val last = ChallengeSolverBusinessService.remaining(solvers, setOf("a"), challenges)
        assertEquals(20_000, ChallengeSolverBusinessService.attemptMillis(last, 45_000))
        assertEquals(5_000, ChallengeSolverBusinessService.attemptMillis(last, 5_000))
        assertTrue(ChallengeSolverBusinessService.remaining(solvers, setOf("a", "c"), challenges).isEmpty())

        // A solver without the scope is neither tried nor counted in the share.
        val checks = ChallengeSolver("d", "D", "http://d", service = SolverService.TRAWL, scopes = setOf(SolverScope.SITE_CHECKS))
        assertEquals(all, ChallengeSolverBusinessService.remaining(solvers + checks, emptySet(), challenges))
        assertEquals(listOf(checks), ChallengeSolverBusinessService.remaining(solvers + checks, emptySet(), SolverScope.SITE_CHECKS))
    }

    @Test
    fun `a solver has at least one of the scopes of its type, and pages only with challenges`() {
        fun solver(
            service: SolverService,
            vararg scopes: SolverScope,
        ) = ChallengeSolver("a", "A", "http://a", service = service, scopes = scopes.toSet())
        for (accepted in listOf(
            solver(SolverService.TRAWL, *SolverScope.entries.toTypedArray()),
            solver(SolverService.TRAWL, SolverScope.SITE_CHECKS),
            solver(SolverService.TRAWL, SolverScope.CHALLENGES, SolverScope.SITE_CHECKS),
            solver(SolverService.FLARESOLVERR, SolverScope.CHALLENGES),
        )) {
            assertEquals(listOf(accepted), RunnerSettings(solvers = listOf(accepted)).solvers)
        }
        for (refused in listOf(
            solver(SolverService.TRAWL),
            solver(SolverService.TRAWL, SolverScope.PAGES),
            solver(SolverService.TRAWL, SolverScope.PAGES, SolverScope.SITE_CHECKS),
            solver(SolverService.FLARESOLVERR, SolverScope.CHALLENGES, SolverScope.SITE_CHECKS),
        )) {
            val violation = assertThrows(RunnerRuleViolation::class.java) { RunnerSettings(solvers = listOf(refused)) }
            assertEquals(RunnerRuleViolation.INVALID_SOLVER_SCOPE to 0, violation.code to violation.item, refused.toString())
        }
    }

    @Test
    fun `workers above the processors are refused unless already saved, and run at the maximum`() {
        val six = RunnerSettings(workers = 6)
        assertEquals(
            RunnerRuleViolation.WORKERS_ABOVE_MAX,
            assertThrows(RunnerRuleViolation::class.java) { six.checkWorkers(4, previous = 2) }.code,
        )
        six.checkWorkers(4, previous = 6)
        assertEquals(4, six.workersInUse(4))
        assertEquals(2, RunnerSettings().workersInUse(16))
    }
}
