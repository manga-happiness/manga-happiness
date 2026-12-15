package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.RunnerAdministration
import app.mangahappiness.application.RunnerReleases
import app.mangahappiness.application.models.RunnerProcessStatus
import app.mangahappiness.application.services.RunnerAdministrationService
import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerUpdatePolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicLong

class RunnerTunablesTest {
    private var saved = RunnerSettings(flareSolverrUrl = "http://old:8191")
    private var reads = 0
    private val store =
        object : RunnerSettingsStore {
            override fun runnerSettings(): RunnerSettings {
                reads++
                return saved
            }

            override fun saveRunnerSettings(settings: RunnerSettings) {
                saved = settings
            }
        }
    private val clock = AtomicLong(1_000)
    private val tunables = RunnerTunables(store, clock = clock::get)

    @Test
    fun `cached settings serve readers until their time to live ends`() {
        tunables.settings()
        saved = saved.copy(flareSolverrUrl = "http://new:8191")
        assertEquals("http://old:8191", tunables.solver().flareSolverrUrl)
        clock.addAndGet(2_000)
        assertEquals("http://new:8191", tunables.solver().flareSolverrUrl)
        assertEquals(2, reads)
    }

    @Test
    fun `a committed save is seen by the FlareSolverr change it triggers`() {
        val asked = mutableListOf<String?>()
        val service =
            RunnerAdministrationService(
                store,
                Unused,
                Idle,
                availableProcessors = { 4 },
                flareSolverrChanged = { asked += tunables.solver().flareSolverrUrl },
                saved = tunables::invalidate,
            )
        // The solver has just read the settings, so they are cached.
        assertEquals("http://old:8191", tunables.solver().flareSolverrUrl)

        // Like the business transaction, one after-commit action per key: a second one replaces the first.
        val actions = linkedMapOf<Any, () -> Unit>()
        service.save(saved.copy(flareSolverrUrl = "http://new:8191", updatePolicy = RunnerUpdatePolicy.OFF)) { actions[service] = it }
        actions.values.forEach { it() }

        assertEquals(listOf<String?>("http://new:8191"), asked)
        assertEquals("http://new:8191", tunables.solver().flareSolverrUrl)
    }

    @Test
    fun `a read that began before an invalidation is not kept`() {
        lateinit var racing: RunnerTunables
        var invalidateDuringRead = true
        val store =
            object : RunnerSettingsStore {
                override fun runnerSettings(): RunnerSettings {
                    val value = saved
                    if (invalidateDuringRead) {
                        // A save commits and invalidates while this read still holds the previous values.
                        invalidateDuringRead = false
                        saved = saved.copy(flareSolverrUrl = "http://new:8191")
                        racing.invalidate()
                    }
                    return value
                }

                override fun saveRunnerSettings(settings: RunnerSettings) = Unit
            }
        racing = RunnerTunables(store, clock = clock::get)
        assertEquals("http://old:8191", racing.solver().flareSolverrUrl)
        assertEquals("http://new:8191", racing.solver().flareSolverrUrl)
    }

    private object Idle : RunnerAdministration {
        override fun status() = RunnerProcessStatus("STOPPED", null, null, false, null, 0, null, null)

        override fun activeOperations() = 0

        override fun restart() = 0
    }

    private object Unused : RunnerReleases {
        override fun overview() = error("unused")

        override fun check() = error("unused")

        override fun install(version: String) = error("unused")

        override fun installAutomatically() = error("unused")

        override fun returnToPrevious() = error("unused")

        override fun returnToBundled() = error("unused")
    }
}
