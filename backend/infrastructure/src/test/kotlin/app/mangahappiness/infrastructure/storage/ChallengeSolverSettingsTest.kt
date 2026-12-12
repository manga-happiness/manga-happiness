package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.RuntimeChallengeSolver
import app.mangahappiness.application.services.ChallengeSolverService
import app.mangahappiness.application.stores.ChallengeSolverSettingsStore
import app.mangahappiness.domain.models.source.ChallengeSolverSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path

@WithPersistence
class ChallengeSolverSettingsTest {
    @TempDir lateinit var directory: Path

    /** Limit the fake runner applies; null makes every runner call fail as unavailable. */
    private var runner: RuntimeChallengeSolver? = RuntimeChallengeSolver(1, false)
    private val applied = mutableListOf<Int>()

    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, args ->
            val current = runner ?: throw SourceFailure("RUNTIME_UNAVAILABLE", true)
            when (method.name) {
                "challengeSolver" -> {
                    current
                }

                "configureChallengeSolver" -> {
                    val value = args!![0] as Int
                    applied += value
                    RuntimeChallengeSolver(value, true).also { runner = it }
                }

                else -> {
                    error("Unexpected runtime call: ${method.name}")
                }
            }
        } as SourceRuntime

    private fun store(name: String) = PersistenceFixture(directory.resolve(name)).bean<ChallengeSolverSettingsStore>()

    @Test
    fun `the default limit is one and a saved value persists`() {
        val store = store("settings.sqlite")
        assertEquals(ChallengeSolverSettings(1), store.challengeSolverSettings())
        store.saveChallengeSolverSettings(ChallengeSolverSettings(4))
        assertEquals(4, store("settings.sqlite").challengeSolverSettings().maxConcurrent)
    }

    @Test
    fun `limits outside one to eight are rejected`() {
        for (invalid in listOf(0, -1, 9)) {
            assertThrows(IllegalArgumentException::class.java) { ChallengeSolverSettings(invalid) }
        }
    }

    @Test
    fun `saving sends the limit to the runner`() {
        val service = ChallengeSolverService(store("save.sqlite"), runtime)
        service.save(ChallengeSolverSettings(3))
        assertEquals(listOf(3), applied)
        assertFalse(service.synchronize())
    }

    @Test
    fun `a value saved while the runner is unavailable is sent when it returns`() {
        val service = ChallengeSolverService(store("offline.sqlite"), runtime)
        runner = null
        service.save(ChallengeSolverSettings(2))
        assertEquals(2, service.settings().maxConcurrent)
        assertTrue(applied.isEmpty())
        runner = RuntimeChallengeSolver(1, false)
        assertTrue(service.synchronize())
        assertEquals(listOf(2), applied)
    }

    @Test
    fun `a restarted runner receives the persisted limit again`() {
        val service = ChallengeSolverService(store("restart.sqlite"), runtime)
        service.save(ChallengeSolverSettings(5))
        runner = RuntimeChallengeSolver(1, false)
        assertTrue(service.synchronize())
        assertEquals(listOf(5, 5), applied)
        assertFalse(service.synchronize())
    }

    @Test
    fun `the default limit is still applied to an unconfigured runner`() {
        val service = ChallengeSolverService(store("default.sqlite"), runtime)
        assertTrue(service.synchronize())
        assertEquals(listOf(1), applied)
    }
}
