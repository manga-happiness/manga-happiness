package app.mangahappiness.infrastructure.distribution

import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI

/** One answer of [FixtureEngine]: a status, headers and a whole body. */
internal class FixtureResponse(
    val status: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
)

/** A Ktor engine answering every request in memory, for transport tests that need hosts like api.github.com. */
internal class FixtureEngine(
    private val answer: suspend (HttpRequestData) -> FixtureResponse,
) : HttpClientEngineBase("fixture") {
    override val config = HttpClientEngineConfig()
    override val supportedCapabilities: Set<HttpClientEngineCapability<*>> = setOf(HttpTimeoutCapability)

    @InternalAPI
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val response = answer(data)
        return HttpResponseData(
            HttpStatusCode.fromValue(response.status),
            GMTDate(),
            Headers.build { response.headers.forEach { (name, value) -> append(name, value) } },
            HttpProtocolVersion.HTTP_1_1,
            ByteReadChannel(response.body),
            callContext(),
        )
    }
}
