package app.mangahappiness.infrastructure.runtime.solver

import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessDirection
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The solver client handles exactly what the contract lets a solver send, and sends only what it declares. */
class SolverContractCoverageTest {
    private val contract = ProcessContract.bundled

    @Test
    fun `solver message types match the contract at every level`() {
        for (level in contract.levels) {
            assertEquals(contract.types(level, ProcessRole.SOLVER, ProcessDirection.UP), SolverProcess.HANDLED_TYPES, "level $level up")
            assertEquals(contract.types(level, ProcessRole.SOLVER, ProcessDirection.DOWN), SolverProcess.SENT_TYPES, "level $level down")
        }
    }
}
