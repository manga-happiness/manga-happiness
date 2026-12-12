package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.OutboundProxyEdit
import app.mangahappiness.application.models.ProxyCredentialEdit
import app.mangahappiness.application.models.SourceProxyEdit
import app.mangahappiness.application.services.OutboundProxyService
import app.mangahappiness.application.stores.OutboundProxyStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.domain.models.proxies.SourceProxyMode
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.infrastructure.runtime.RunnerHarness
import app.mangahappiness.infrastructure.trackers.exchange
import app.mangahappiness.infrastructure.trackers.trackerHttpClient
import com.sun.net.httpserver.HttpServer
import io.ktor.http.HttpMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path

@WithPersistence
@Timeout(45)
class OutboundProxyEndToEndTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `tracked proxy order and source overrides reach the runner and only an inherited session changes`() {
        val origin = local("direct")
        val fallback = local("all")
        val tracker = local("trackers")
        val override = local("override")
        val address = "http://127.0.0.1:${origin.address.port}/"
        val fixture = PersistenceFixture(directory.resolve("proxies.sqlite"))
        val installations = fixture.bean<SourceInstallationStore>()
        lateinit var harness: RunnerHarness
        val proxies =
            OutboundProxyService(fixture.bean<OutboundProxyStore>(), installations) { diff ->
                if (diff.sources.isNotEmpty()) harness.supervisor.networkChanged()
            }
        try {
            RunnerHarness(directory.resolve("runner"), installations, sourceRoutes = proxies::sourceRoutes).use { runner ->
                harness = runner
                val sources = listOf("test.inherits", "test.overrides", "test.direct")
                for (source in sources) {
                    val offer = RunnerHarness.store(runner.packagesRoot, module = testModule(address), sourceId = source)
                    assertTrue(
                        installations.createInstallation(
                            SourceInstallation(source, "r1", SourceOriginKind.LOCAL_BUNDLED, null, null, offer, 1),
                        ),
                    )
                }
                val all = edit("all", fallback, ProxyCoverage.All)
                val trackers = edit("trackers", tracker, ProxyCoverage.Selected(setOf(ProxyCategory.TRACKERS)))
                var config = proxies.replaceList(0, listOf(trackers, all))
                proxies.saveSource(
                    "test.overrides",
                    null,
                    SourceProxyEdit(SourceProxyMode.OVERRIDE, endpoint(override), ProxyCredentialEdit.Keep),
                )
                proxies.saveSource("test.direct", null, SourceProxyEdit(SourceProxyMode.DISABLED, null, ProxyCredentialEdit.Keep))

                fun searchAll() =
                    sources.map {
                        runner.runtime
                            .search(it, 1, "", emptyMap())
                            .items
                            .single()
                            .title
                    }

                fun generations() =
                    runner.runtime
                        .state()
                        .sessions
                        .associate { it.sourceId to it.generation }

                trackerHttpClient { proxies.route(ProxyCategory.TRACKERS) }.use { client ->
                    fun trackerRoute() = client.exchange(HttpMethod.Get, address, emptyMap(), limit = 100).body.decodeToString()
                    assertEquals("\"trackers\"", trackerRoute())
                    assertEquals(listOf("all", "override", "direct"), searchAll())
                    val original = generations()
                    assertEquals(3, original.size)
                    val (trackerRow, allRow) = config.list.proxies
                    config = proxies.replaceList(config.list.revision, listOf(all.copy(id = allRow.id), trackers.copy(id = trackerRow.id)))
                    assertEquals("\"all\"", trackerRoute())
                    assertEquals(listOf("all", "override", "direct"), searchAll())
                    assertEquals(original, generations())

                    proxies.replaceList(
                        config.list.revision,
                        listOf(all.copy(id = allRow.id, endpoint = endpoint(tracker)), trackers.copy(id = trackerRow.id)),
                    )
                    assertEquals(listOf("trackers", "override", "direct"), searchAll())
                    val changed = generations()
                    assertEquals(original.getValue("test.inherits") + 1, changed.getValue("test.inherits"))
                    assertEquals(original.getValue("test.overrides"), changed.getValue("test.overrides"))
                    assertEquals(original.getValue("test.direct"), changed.getValue("test.direct"))
                }
            }
        } finally {
            listOf(origin, fallback, tracker, override).forEach { it.stop(0) }
        }
    }

    private fun local(label: String): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.use {
                    val body = "\"$label\"".toByteArray()
                    it.responseHeaders.set("Content-Type", "application/json")
                    it.sendResponseHeaders(200, body.size.toLong())
                    it.responseBody.write(body)
                }
            }
            start()
        }

    private fun edit(
        name: String,
        server: HttpServer,
        coverage: ProxyCoverage,
    ) = OutboundProxyEdit(null, name, true, endpoint(server), coverage, ProxyCredentialEdit.Keep)

    private fun endpoint(server: HttpServer) = ProxyEndpoint("127.0.0.1", server.address.port)

    private fun testModule(address: String) =
        """
        import { defineSource } from '@manga-happiness/extractor-sdk';
        import fixture from './fixture.json' with { type: 'json' };
        export const manifest = fixture.manifest;
        export const createSource = defineSource(manifest, (context) => ({
          async getSearchManga(_input, options) {
            const response = await context.http.request({ url: '$address', signal: options?.signal });
            const title = await response.json();
            return { page: 1, hasNextPage: false, items: [{ sourceId: manifest.id, id: 'm', title, url: '$address', metadata: {} }] };
          },
          async getMangaUpdate(input) { return { manga: input.manga }; },
          async getPageList() { return []; },
          async getImage() { throw new Error('unused'); },
          async getFilters() { return []; },
          async getPreferences() { return []; },
          upstreamIdentity: { toLocal: async () => [], toUpstream: async () => [] },
        }));
        export const sources = { [manifest.id]: { manifest, createSource } };
        """.trimIndent()
}
