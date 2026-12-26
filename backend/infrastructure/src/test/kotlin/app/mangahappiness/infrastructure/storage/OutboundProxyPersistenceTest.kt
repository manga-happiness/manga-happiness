package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.OutboundProxyEdit
import app.mangahappiness.application.models.OutboundProxyFailure
import app.mangahappiness.application.models.ProxyCredentialEdit
import app.mangahappiness.application.models.ProxyCredentials
import app.mangahappiness.application.models.SourceProxyEdit
import app.mangahappiness.application.services.OutboundProxyService
import app.mangahappiness.application.stores.OutboundProxyStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.application.stores.SourcePageDeliveryStore
import app.mangahappiness.domain.models.proxies.NetworkPlanDiff
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.domain.models.proxies.SourceProxyMode
import app.mangahappiness.infrastructure.storage.exposed.tables.OutboundProxiesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.QueueEventsTable
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class OutboundProxyPersistenceTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `list revisions protect writes and both credential fields are encrypted`() {
        val fixture = PersistenceFixture(directory.resolve("proxies.sqlite"))
        val store = fixture.bean<OutboundProxyStore>()
        val initial = store.list()
        val supplied = ProxyCredentials("private-proxy-login", "private-proxy-password")
        val edit = proxy("main", ProxyCredentialEdit.Set(supplied))
        assertTrue(store.replaceList(initial.revision, listOf(edit)))
        val saved = store.list()
        assertFalse(store.replaceList(initial.revision, emptyList()))
        assertEquals(saved, store.list())

        val row = saved.proxies.single()
        val cell =
            fixture.persistence.db.read {
                checkNotNull(OutboundProxiesTable.selectAll().single()[OutboundProxiesTable.credential])
            }
        assertTrue(cell.startsWith("v1:"))
        assertFalse(fixture.persistedBytes().contains(supplied.username))
        assertFalse(fixture.persistedBytes().contains(supplied.password))
        assertEquals(supplied.username, store.listCredentials(row.id)?.username)
        assertEquals(supplied.password, store.listCredentials(row.id)?.password)

        val changed = edit.copy(id = row.id, endpoint = ProxyEndpoint("new.example", 3128), credentials = ProxyCredentialEdit.Keep)
        assertTrue(store.replaceList(saved.revision, listOf(changed)))
        assertNotEquals(
            row.revision,
            store
                .list()
                .proxies
                .single()
                .revision,
        )
        assertEquals(supplied.password, store.listCredentials(row.id)?.password)
    }

    @Test
    fun `positions can be swapped without rewriting route revisions`() {
        val fixture = PersistenceFixture(directory.resolve("positions.sqlite"))
        val store = fixture.bean<OutboundProxyStore>()
        val first = proxy("first", ProxyCredentialEdit.Keep)
        val second = proxy("second", ProxyCredentialEdit.Keep)
        assertTrue(store.replaceList(store.list().revision, listOf(first, second)))
        val saved = store.list()
        val (savedFirst, savedSecond) = saved.proxies
        assertTrue(
            store.replaceList(
                saved.revision,
                listOf(second.copy(id = savedSecond.id), first.copy(id = savedFirst.id)),
            ),
        )
        assertEquals(saved.proxies.reversed(), store.list().proxies)
    }

    @Test
    fun `service publishes only effective changes and retains credentials through edits`() {
        val fixture = PersistenceFixture(directory.resolve("service.sqlite"))
        fixture.installFixtureSource()
        val store = fixture.bean<OutboundProxyStore>()
        val events = mutableListOf<NetworkPlanDiff>()
        val service = OutboundProxyService(store, fixture.bean<SourceInstallationStore>()) { events.add(it) }
        val credentials = ProxyCredentialEdit.Set(ProxyCredentials("service-user", "service-password"))
        val all = proxy("all", credentials).copy(coverage = ProxyCoverage.All)
        val trackers = proxy("trackers", ProxyCredentialEdit.Keep)
        val initial = service.replaceList(0, listOf(all, trackers))
        val (first, second) = initial.list.proxies
        val keep = all.copy(id = first.id, credentials = ProxyCredentialEdit.Keep)
        val edited = trackers.copy(id = second.id, endpoint = ProxyEndpoint("edited.example", 3128))
        val shadowed = service.replaceList(initial.list.revision, listOf(keep, edited))
        assertEquals(1, events.size)
        assertEquals("service-password", service.route(ProxyCategory.TRACKERS).credentials?.password)

        service.replaceList(shadowed.list.revision, listOf(edited, keep))
        assertEquals(NetworkPlanDiff(setOf(ProxyCategory.TRACKERS), emptySet()), events.last())
        assertEquals(
            "service-password",
            service
                .sourceRoutes()
                .getValue("source")
                .credentials
                ?.password,
        )
        val conflict = assertThrows<OutboundProxyFailure> { service.replaceList(shadowed.list.revision, emptyList()) }
        assertEquals(OutboundProxyFailure.STALE_REVISION, conflict.code)
        val durable = fixture.persistence.db.read { QueueEventsTable.selectAll().map { it[QueueEventsTable.kind] } }
        assertEquals(2, durable.count { it == "network-plan-changed" })
    }

    @Test
    fun `removing an installed source clears its override and reinstall inherits`() {
        val fixture = PersistenceFixture(directory.resolve("source-proxy.sqlite"))
        fixture.installFixtureSource()
        val store = fixture.bean<OutboundProxyStore>()
        val installations = fixture.bean<SourceInstallationStore>()
        val override =
            SourceProxyEdit(
                SourceProxyMode.OVERRIDE,
                ProxyEndpoint("override.example", 3128),
                ProxyCredentialEdit.Set(ProxyCredentials("private-user", "private-password")),
            )
        assertTrue(store.saveSourceMode("source", null, override))
        assertFalse(store.saveSourceMode("source", null, override))
        assertFalse(installations.removeInstallation("source", "wrong-revision"))
        assertEquals(SourceProxyMode.OVERRIDE, store.sourceModes().getValue("source").mode)
        // Whether a solver may deliver its pages belongs to the installed source too.
        val delivery = fixture.bean<SourcePageDeliveryStore>()
        assertEquals(emptySet<String>(), delivery.pageDeliverySources())
        assertFalse(delivery.savePageDelivery("absent", true))
        assertTrue(delivery.savePageDelivery("source", true))
        assertTrue(delivery.savePageDelivery("source", true))
        assertEquals(setOf("source"), delivery.pageDeliverySources())

        assertTrue(installations.removeInstallation("source", "fixture-a"))
        fixture.installFixtureSource(revision = "fixture-b")
        assertFalse(store.sourceModes().containsKey("source"))
        assertEquals(null, store.sourceCredentials("source"))
        assertEquals(emptySet<String>(), delivery.pageDeliverySources())
        delivery.savePageDelivery("source", true)
        delivery.savePageDelivery("source", false)
        assertEquals(emptySet<String>(), delivery.pageDeliverySources())
    }

    private fun proxy(
        name: String,
        credentials: ProxyCredentialEdit,
    ) = OutboundProxyEdit(
        null,
        name,
        true,
        ProxyEndpoint("$name.example", 3128),
        ProxyCoverage.Selected(setOf(ProxyCategory.TRACKERS)),
        credentials,
    )
}
