package app.mangahappiness.domain

import app.mangahappiness.domain.models.runner.RunnerRuleViolation
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerVersion
import app.mangahappiness.domain.models.runner.RunnerVersionRange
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
        for (url in listOf("ftp://solver", "http://user:pass@solver:8191", "http://solver:8191/\n", "solver:8191")) {
            assertEquals(
                RunnerRuleViolation.INVALID_FLARESOLVERR_URL,
                assertThrows(RunnerRuleViolation::class.java) { RunnerSettings(flareSolverrUrl = url) }.code,
                url,
            )
        }
        RunnerSettings(idleMinutes = 0, flareSolverrUrl = "http://flaresolverr:8191/v1")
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
