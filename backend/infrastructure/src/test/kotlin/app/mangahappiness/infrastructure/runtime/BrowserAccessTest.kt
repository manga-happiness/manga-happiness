package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.BrowserAccessFailure
import app.mangahappiness.application.BrowserPeer
import app.mangahappiness.application.BrowserPipe
import app.mangahappiness.application.BrowserTransport
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.services.BrowserAccessService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.infrastructure.storage.BusinessRepositories
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path

@WithPersistence
class BrowserAccessTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `ticket binds one intervention generation and expiry without granting a later browser`() {
        var now = 1000L
        var generation = 1L
        var state = "VALIDATING"
        var available = true
        val repository = BusinessRepositories(PersistenceFixture(directory.resolve("business.sqlite")))
        val runtime =
            Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
                if (method.name != "state") error("Unused runtime method")
                RuntimeState(
                    listOf(SourceSession("session", "source", generation, 1, state)),
                    listOf(
                        Intervention(
                            "first",
                            "session",
                            "source",
                            state,
                            "READER_VERIFICATION_REQUIRED",
                            listOf("operation"),
                            1,
                            now,
                            available,
                        ),
                    ),
                )
            } as SourceRuntime
        val source =
            SourceService(
                runtime,
                repository,
                app.mangahappiness.infrastructure.storage
                    .MemoryTransientCatalog(),
                repository,
                {
                    now
                },
                library = repository,
                cacheSettings = repository,
            )
        val connected = mutableListOf<String>()
        var displayReady = false
        val transport =
            object : BrowserTransport {
                override fun available(
                    interventionId: String,
                    sessionId: String,
                    sessionGeneration: Long,
                ): Boolean = displayReady && interventionId == "first" && sessionId == "session" && sessionGeneration == generation

                override fun connect(
                    interventionId: String,
                    sessionId: String,
                    sessionGeneration: Long,
                    peer: BrowserPeer,
                ): BrowserPipe {
                    check(sessionId == "session" && sessionGeneration == generation)
                    check(
                        org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                            .currentOrNull() == null,
                    )
                    connected += interventionId
                    return object : BrowserPipe {
                        override fun send(bytes: ByteArray) {
                            peer.send(bytes)
                        }

                        override fun close() {}
                    }
                }
            }
        val access = BrowserAccessService(source, runtime, transport, { now })
        val peer =
            object : BrowserPeer {
                override fun send(bytes: ByteArray) {}

                override fun close() {}
            }

        fun ticket(): String = access.issue("first").url.substringAfter("ticket=")
        assertEquals("BROWSER_UNAVAILABLE", assertThrows(BrowserAccessFailure::class.java) { ticket() }.code)
        displayReady = true
        val once = ticket()
        access.connect("first", once, peer).close()
        assertThrows(BrowserAccessFailure::class.java) { access.connect("first", once, peer) }
        val other = ticket()
        assertThrows(BrowserAccessFailure::class.java) { access.connect("second", other, peer) }
        val stale = ticket()
        generation++
        assertThrows(BrowserAccessFailure::class.java) { access.connect("first", stale, peer) }
        val expired = ticket()
        now += 30_001
        assertThrows(BrowserAccessFailure::class.java) { access.connect("first", expired, peer) }
        available = false
        assertThrows(BrowserAccessFailure::class.java) { ticket() }
        available = true
        state = "RESOLVED"
        assertThrows(BrowserAccessFailure::class.java) { ticket() }
        assertEquals(listOf("first"), connected)
    }
}
