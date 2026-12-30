package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessDirection
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Every message type the runner client sends or accepts is declared by every contract level it may agree on. */
class RunnerContractCoverageTest {
    private val contract = ProcessContract.bundled

    @Test
    fun `the contract declares every supported level`() {
        assertEquals(listOf("1.0", "1.1", "1.2", "1.3", "1.4", "1.5"), contract.levels)
    }

    @Test
    fun `fields added at level 1_2 are refused at earlier levels`() {
        val chapter =
            """{"sourceId":"s","id":"c","url":"https://fixture.invalid/c","metadata":{},"mangaId":"m","name":"1",""" +
                """"thumbnailUrl":"https://fixture.invalid/c.jpg"}"""
        val submit =
            Json.parseToJsonElement(
                """{"t":"submit","operationId":"o","sourceId":"s","sourceRevision":"r","method":"getPageList",""" +
                    """"input":{"chapter":$chapter},"wait":"interactive"}""",
            ) as JsonObject
        assertTrue(contract.validate("1.2", ProcessRole.RUNNER, ProcessDirection.DOWN, submit).isEmpty())
        for (level in listOf("1.0", "1.1")) {
            assertFalse(contract.validate(level, ProcessRole.RUNNER, ProcessDirection.DOWN, submit).isEmpty(), level)
        }
    }

    @Test
    fun `the client sends only message types the contract declares`() {
        for (level in contract.levels) {
            val declared = contract.types(level, ProcessRole.RUNNER, ProcessDirection.DOWN)
            val undeclared = RunnerConnection.sentTypes(level) - declared
            assertTrue(undeclared.isEmpty(), "Level $level does not declare the outgoing message types $undeclared")
        }
    }

    @Test
    fun `the client handles every message type the contract lets the runner send, and nothing else`() {
        for (level in contract.levels) {
            val declared = contract.types(level, ProcessRole.RUNNER, ProcessDirection.UP)
            val unhandled = declared - RunnerConnection.handledTypes(level)
            val undeclared = RunnerConnection.handledTypes(level) - declared
            assertTrue(unhandled.isEmpty(), "Level $level declares incoming message types the client ignores: $unhandled")
            assertTrue(undeclared.isEmpty(), "The client accepts incoming message types level $level does not declare: $undeclared")
        }
    }

    @Test
    fun `every request kind the client sends is a request the contract declares`() {
        val samples =
            mapOf(
                "preferences" to """{"t":"request","rid":1,"of":"preferences","sourceId":"s","revision":"r"}""",
                "save-preferences" to """{"t":"request","rid":1,"of":"save-preferences","sourceId":"s","revision":"r","values":{}}""",
                "configure-session" to
                    """{"t":"request","rid":1,"of":"configure-session","sessionId":"x","expectedGeneration":1,""" +
                    """"identity":{"userAgent":"UA","policy":"fixed"},"cookies":[]}""",
                "retry-session" to """{"t":"request","rid":1,"of":"retry-session","sessionId":"x","expectedGeneration":1}""",
                "retry-source" to """{"t":"request","rid":1,"of":"retry-source","sourceId":"s","revision":"r"}""",
                "load-revision" to
                    """{"t":"request","rid":1,"of":"load-revision","operationId":"o","sourceId":"s","revision":"r",""" +
                    """"hash":"${"a".repeat(64)}","packageVersion":1,"manifest":{"manifestVersion":1,"entrypoint":"index.mjs",""" +
                    """"id":"s","name":"S","language":"en","version":"1.0.0","capabilities":${FakeRunner.CAPABILITIES}}}""",
                "revoke-revision" to
                    """{"t":"request","rid":1,"of":"revoke-revision","operationId":"o","sourceId":"s","revision":"r","uninstall":true}""",
                "usage" to """{"t":"request","rid":1,"of":"usage"}""",
                "configure-network" to
                    """{"t":"request","rid":1,"of":"configure-network","routes":[{"sourceId":"s","routeId":"opaque",""" +
                    """"proxy":{"host":"proxy","port":3128,"username":"u","password":"p"}}]}""",
                "configure" to
                    """{"t":"request","rid":1,"of":"configure","settings":{"workers":2,"heartbeatMs":5000,"maxChunkBytes":262144}}""",
            )
        assertTrue(
            samples.keys == RunnerConnection.REQUEST_KINDS,
            "Every request kind needs a sample: ${RunnerConnection.REQUEST_KINDS - samples.keys}",
        )
        for ((kind, text) in samples) {
            val header = Json.parseToJsonElement(text) as JsonObject
            check(header["of"] == JsonPrimitive(kind))
            for (level in contract.levels) {
                val violations = contract.validate(level, ProcessRole.RUNNER, ProcessDirection.DOWN, header)
                assertTrue(violations.isEmpty(), "Level $level does not declare the request kind $kind: $violations")
            }
        }
    }
}
