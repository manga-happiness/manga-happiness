package app.mangahappiness.infrastructure.runtime.channel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProcessContractTest {
    private val contract = ProcessContract.bundled

    private fun header(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test
    fun `every schema the catalogue names has its file and loads`() {
        val names = contract.schemaNames()
        assertTrue(names.isNotEmpty())
        for (name in names) {
            val resource = ProcessContract::class.java.classLoader.getResource("runner-contract/v1/schema/$name.json")
            assertTrue(resource != null, "missing schema file for $name")
            contract.schema(name)
        }
    }

    @Test
    fun `the handshake level declares the handshake of both roles`() {
        assertTrue(ProcessContract.HANDSHAKE_LEVEL in contract.levels)
        for (role in ProcessRole.entries) {
            assertTrue(contract.declares(ProcessContract.HANDSHAKE_LEVEL, role, ProcessDirection.UP, "hello"), role.label)
            assertTrue(contract.declares(ProcessContract.HANDSHAKE_LEVEL, role, ProcessDirection.DOWN, "welcome"), role.label)
        }
        assertTrue(contract.declares("1.0", ProcessRole.RUNNER, ProcessDirection.UP, "chunk"))
        assertFalse(contract.declares("1.0", ProcessRole.RUNNER, ProcessDirection.DOWN, "chunk"))
    }

    @Test
    fun `headers are validated by type, role and direction`() {
        val ready = header("""{"t":"ready"}""")
        assertEquals(emptyList<ProcessContractViolation>(), contract.validate("1.0", ProcessRole.RUNNER, ProcessDirection.UP, ready))
        assertEquals(
            listOf(ProcessContractViolation("/t", "unknown-message")),
            contract.validate("1.0", ProcessRole.RUNNER, ProcessDirection.DOWN, ready),
        )
        assertEquals(
            listOf(ProcessContractViolation("/t", "type")),
            contract.validate("1.0", ProcessRole.RUNNER, ProcessDirection.UP, header("{}")),
        )
        val solverHello = header("""{"t":"hello","role":"solver","version":"1.0.0","contract":["1.0"]}""")
        assertTrue(contract.validate("1.0", ProcessRole.SOLVER, ProcessDirection.UP, solverHello).isEmpty())
        assertFalse(contract.validate("1.0", ProcessRole.RUNNER, ProcessDirection.UP, solverHello).isEmpty())
    }
}
