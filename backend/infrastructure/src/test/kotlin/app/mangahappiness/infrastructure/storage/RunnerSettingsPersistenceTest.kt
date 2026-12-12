package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerUpdatePolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class RunnerSettingsPersistenceTest {
    @TempDir lateinit var directory: Path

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
                flareSolverrUrl = "http://flaresolverr:8191/v1",
                flareSolverrTimeoutSeconds = 90,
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
